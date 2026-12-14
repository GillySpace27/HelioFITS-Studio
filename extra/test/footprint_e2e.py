#!/usr/bin/env python3
"""End-to-end check of the footprint filter (plan E) against reproject's adaptive resampler.

    footprint_e2e.py prepare DIR
        Writes DIR/pattern.fits, white noise on a 512 x 512 helioprojective TAN grid rotated by
        CROTA2 = 30 degrees, and DIR/calib.fits, the same grid holding Gaussian marks of known
        centre and height; and patternA.fits and calibA.fits, the same with CDELT2 half of CDELT1,
        whose map from output pixels to texels is anisotropic.
    footprint_e2e.py states DIR
        Reads DIR/first.exr.hfrec (the record of an -export exr of pattern.fits) and writes one
        state per case in CASES: the same scene, the camera's field of view set so that one output
        pixel spans a known number of texels, the layer at block factor 1 (so the footprint does
        all the reduction), linear (gamma 1) and with the footprint on or off.
    footprint_e2e.py check DIR
        Reads the .Y (data) channel of each case's DIR/<case>.exr. The marks in calib give the map
        from output pixels to texels, fitted as an affine map; the pattern is then resampled with
        reproject.adaptive.deforest.map_coordinates through that same map (Gaussian kernel, width
        1.3, sample region 4, boundary "ignore": the values the shader follows) and compared,
        pixel by pixel, over output pixels whose whole sample region lies on the image.

What has to hold, and how it can fail.
  * The footprint matches reproject: RMS difference within RMS_TOL and the worst within MAX_TOL.
  * The same comparison discriminates. Against reproject with kernel width 1.0 or 1.6 instead of
    1.3, and with the footprint off (the nearest texel), the RMS difference is at least
    DISCRIMINATION times RMS_TOL, so a wrong width or a footprint that never ran fails.
The calibration itself is checked: the fitted map's scale must be the one the state asked for
within 0.2 percent, and the marks must sit on it within 0.05 output pixels RMS.

Tolerances. The EXR stores half floats (a step of 2^-12 just under 0.5, and the capture rounds toward
zero, pixel_density_e2e.py), the shader sums in single precision, and the affine fit puts each
sample point a few hundredths of a texel off; a white-noise pattern smoothed at 1.5 texels moves by
a few hundredths per texel. Measured on Mesa under Xvfb (2026-12-14) and recorded with the
tolerances in CASES' comments.

prepare and states need only the standard library; check needs numpy and reproject (0.21.0 used
here) and prints SKIP without them. Exit 0 on pass, 1 on a failure, 2 on bad arguments.
"""

from __future__ import annotations

import json
import math
import struct
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from pixel_density_e2e import AU_M, RSUN_M, card, expand, read_exr  # noqa: E402

SIZE = 512
CDELT_ARCSEC = 1.0
CROTA2 = 30.0
MARK_SIGMA = 2.0  # texels
MARK_STEP = 40  # texels between marks
KERNEL_WIDTH = 1.3  # reproject's default kernel_width, ImageProcessingSettings.FOOTPRINT_WIDTH
REGION = 4.0  # reproject's default sample_region_width, FOOTPRINT_REGION in imageCommon.frag

# name, texels per output pixel along the first axis, footprint on, file
CASES = (
    ("cal15", 1.5, True, "calib"),
    ("fp15", 1.5, True, "pattern"),
    ("nn15", 1.5, False, "pattern"),
    ("cal27", 2.7, True, "calib"),
    ("fp27", 2.7, True, "pattern"),
    # anisotropic: 0.8 texels per output pixel along one axis, 1.6 along the other, so the smaller
    # singular value is padded to 1 and the kernel is an ellipse at 30 degrees
    ("calA", 0.8, True, "calibA"),
    ("fpA", 0.8, True, "patternA"),
)
# (calibration case, footprint case, footprint-off case or None, first-axis scale, CDELT1 / CDELT2)
GROUPS = (("cal15", "fp15", "nn15", 1.5, 1.0), ("cal27", "fp27", None, 2.7, 1.0), ("calA", "fpA", None, 0.8, 2.0))
# Measured on Mesa under Xvfb (2026-12-14): RMS 2.3e-4 and worst 1.5e-3 (1.5), 2.2e-4 and 7.0e-4 (2.7).
RMS_TOL = 5e-4
MAX_TOL = 3e-3
DISCRIMINATION = 5.0


def header(name: str, cdelt2: float) -> bytes:
    cards = [("SIMPLE", True), ("BITPIX", -32), ("NAXIS", 2), ("NAXIS1", SIZE), ("NAXIS2", SIZE),
             ("TELESCOP", "JHV-TEST"), ("INSTRUME", name.upper()), ("DATE-OBS", "2026-01-01T00:00:00"),
             ("CTYPE1", "HPLN-TAN"), ("CTYPE2", "HPLT-TAN"), ("CUNIT1", "arcsec"), ("CUNIT2", "arcsec"),
             ("CDELT1", CDELT_ARCSEC), ("CDELT2", cdelt2), ("CROTA2", CROTA2),
             ("CRPIX1", SIZE / 2 + 0.5), ("CRPIX2", SIZE / 2 + 0.5), ("CRVAL1", 0.0), ("CRVAL2", 0.0),
             ("DSUN_OBS", AU_M), ("HV_DMIN", 0.0), ("HV_DMAX", 1.0)]
    head = b"".join(card(k, v) for k, v in cards) + b"END".ljust(80)
    return head + b" " * (-len(head) % 2880)


def marks() -> list[tuple[float, float, float]]:
    """(x, y, height) of each calibration mark, x and y 0-based array indices, heights all distinct."""
    centres = [(x, y) for y in range(MARK_STEP, SIZE - MARK_STEP + 1, MARK_STEP)
               for x in range(MARK_STEP, SIZE - MARK_STEP + 1, MARK_STEP)]
    n = len(centres)
    # off the integer grid by a different fraction each, and heights in a scrambled order, so neither
    # the fit nor the identification can lean on a symmetry
    return [(x + 0.25 + 0.5 * ((7 * k) % n) / n, y + 0.5 * ((11 * k) % n) / n, 0.3 + 0.6 * ((13 * k) % n) / (n - 1))
            for k, (x, y) in enumerate(centres)]


def pattern_values() -> list[float]:
    state = 20261214
    out = []
    for _ in range(SIZE * SIZE):  # a 32-bit LCG (Numerical Recipes' constants), uniform in [0.1, 0.9]
        state = (1664525 * state + 1013904223) & 0xFFFFFFFF
        out.append(0.1 + 0.8 * state / 2**32)
    return out


def calib_values() -> list[float]:
    out = [0.05] * (SIZE * SIZE)
    reach = int(5 * MARK_SIGMA) + 1
    for mx, my, h in marks():
        for y in range(int(my) - reach, int(my) + reach + 1):
            for x in range(int(mx) - reach, int(mx) + reach + 1):
                out[y * SIZE + x] += h * math.exp(-((x - mx) ** 2 + (y - my) ** 2) / (2 * MARK_SIGMA ** 2))
    return out


def write_fits(path: Path, name: str, values: list[float], cdelt2: float) -> None:
    body = struct.pack(f">{len(values)}f", *values)
    path.write_bytes(header(name, cdelt2) + body + b"\0" * (-len(body) % 2880))


def prepare(d: Path) -> int:
    d.mkdir(parents=True, exist_ok=True)
    pattern, calib = pattern_values(), calib_values()
    for suffix, cdelt2 in (("", CDELT_ARCSEC), ("A", CDELT_ARCSEC / 2)):
        write_fits(d / f"pattern{suffix}.fits", "pattern", pattern, cdelt2)
        write_fits(d / f"calib{suffix}.fits", "calib", calib, cdelt2)
    (d / "home").mkdir(exist_ok=True)
    print(f"  ok   wrote the pattern and calibration images in {d}")
    return 0


def states(d: Path) -> int:
    record = json.loads((d / "first.exr.hfrec").read_text(encoding="utf-8"))
    view = record["scene"]["viewpoint"]["distanceRsun"]
    height = record["output"]["height"]
    texel = AU_M / RSUN_M * math.tan(math.radians(CDELT_ARCSEC / 3600))  # solar radii per texel
    text = json.dumps(expand(record["native"]["studio_session"]["scene"], str(d / "home")))
    if text.count("pattern.fits") < 1:
        print("  FAIL the first export's scene does not name pattern.fits")
        return 1
    for name, scale, footprint, file in CASES:
        scene = json.loads(text.replace("pattern.fits", f"{file}.fits"))
        state = scene["org.helioviewer.jhv.state"]
        cameras = [layer["data"]["camera"] for layer in state["layers"]
                   if isinstance(layer.get("data"), dict) and "camera" in layer["data"]]
        params = [layer["data"]["imageParams"] for layer in state.get("imageLayers", [])
                  if isinstance(layer.get("data"), dict) and "imageParams" in layer["data"]]
        if len(cameras) != 1 or len(params) != 1:
            print(f"  FAIL expected one camera and one image layer, found {len(cameras)} and {len(params)}")
            return 1
        cameras[0]["fov"] = 2 * math.atan(scale * texel * height / (2 * view))
        cameras[0]["translation"] = [0, 0]
        params[0].update({"pixelSampling": "BlockMean", "blockFactor": 1, "pixelFootprint": footprint,
                          "scalingMode": "Gamma", "gamma": 1.0})
        (d / f"{name}.jhv").write_text(json.dumps(scene), encoding="utf-8")
        print(f"  ok   {name}.jhv: {file}, {scale:g} texels per output pixel, footprint {'on' if footprint else 'off'}")
    return 0


def data_channel(d: Path, name: str):
    import numpy as np

    w, h, channels = read_exr(d / f"{name}.exr")
    data = [n for n in channels if n.endswith(".Y")]
    if len(data) != 1:
        raise ValueError(f"{name}.exr has no single .Y channel: {sorted(channels)}")
    # bottom row first, as a FITS image is stored: the map from output to texels then keeps its
    # orientation. reproject 0.21.0's 2x2 SVD (svd2x2_decompose) returns the second singular value
    # signed, negative for a mirrored map, and its padding max(1, s) then makes that axis 1: read
    # top row first, this comparison measured 0.026 RMS against the shader's footprint for that
    # reason alone (2026-12-14).
    return np.asarray(channels[data[0]], dtype=np.float64).reshape(h, w)[::-1]


def fit_map(cal, scale: float):
    """The affine map output pixel (x, y) -> texel (x, y), from the marks in a calib render."""
    import numpy as np

    m = marks()
    found = []
    background = 0.05
    window = int(math.ceil(4 * MARK_SIGMA / min(scale, 1))) + 1
    peaks = np.argwhere((cal > background + 0.1) & (cal == np.maximum.reduce([np.roll(np.roll(cal, dy, 0), dx, 1)
                                                                                for dy in (-1, 0, 1) for dx in (-1, 0, 1)])))
    kept = []  # one peak per mark: a flat top stored in half floats can tie two neighbours
    for py, px in sorted(peaks.tolist(), key=lambda q: -cal[q[0], q[1]]):
        if all(abs(py - qy) > window or abs(px - qx) > window for qy, qx in kept):
            kept.append((py, px))
    for py, px in kept:
        y0, y1, x0, x1 = py - window, py + window + 1, px - window, px + window + 1
        if y0 < 0 or x0 < 0 or y1 > cal.shape[0] or x1 > cal.shape[1]:
            continue
        patch = np.nan_to_num(cal[y0:y1, x0:x1]) - background
        ys, xs = np.mgrid[y0:y1, x0:x1]
        total = patch.sum()
        found.append((total, (patch * xs).sum() / total, (patch * ys).sum() / total))
    if len(found) != len(m):
        raise ValueError(f"found {len(found)} marks, expected {len(m)}")
    found.sort()
    by_height = sorted(m, key=lambda t: t[2])  # integrated height ranks the marks
    out = np.array([[f[1], f[2], 1.0] for f in found])
    src = np.array([[t[0], t[1]] for t in by_height])
    coef, *_ = np.linalg.lstsq(out, src, rcond=None)  # src = out @ coef
    residual = out @ coef - src
    a = coef[:2].T  # texels per output pixel, columns d/dx and d/dy
    fitted_scale = math.sqrt(abs(np.linalg.det(a)))
    rms_out = math.sqrt((residual ** 2).sum(axis=1).mean()) / fitted_scale
    return coef, fitted_scale, rms_out


def reference(source, coef, shape, width: float):
    import numpy as np
    from reproject.adaptive.deforest import map_coordinates

    def ci(target):
        flat = target.reshape(-1, 2)
        mapped = np.column_stack([flat, np.ones(len(flat))]) @ coef
        return mapped.reshape(target.shape)

    out = np.full((1,) + shape, np.nan)
    map_coordinates(source[None].astype(np.float64), out, ci, kernel="gaussian", kernel_width=width,
                    sample_region_width=REGION, boundary_mode="ignore")
    return out[0]


def check(d: Path) -> int:
    try:
        import numpy as np
        import reproject
    except ImportError as e:
        print(f"SKIP: footprint_e2e check needs numpy and reproject ({e})")
        return 0
    print(f"  reproject {reproject.__version__}, numpy {np.__version__}")
    source = np.asarray(pattern_values(), dtype=np.float64).reshape(SIZE, SIZE)
    source = source.astype(np.float32).astype(np.float64)  # what the FITS holds
    failures = 0
    for cal_name, fp_name, nn_name, scale, aspect in GROUPS:
        try:
            coef, fitted, rms_marks = fit_map(data_channel(d, cal_name), scale)
        except ValueError as e:
            print(f"  FAIL {cal_name}: {e}")
            failures += 1
            continue
        asked = scale * math.sqrt(aspect)  # the square root of texels per output pixel by area
        singular = np.linalg.svd(coef[:2].T, compute_uv=False)
        ok = abs(fitted / asked - 1) < 2e-3 and rms_marks < 0.05
        print(f"  {'ok  ' if ok else 'FAIL'} {cal_name}: fitted {fitted:.5f} texels per output pixel by area (asked {asked:.5f}), "
              f"singular values {singular[0]:.4f} and {singular[1]:.4f}, marks off the fit by {rms_marks:.4f} output pixels RMS")
        failures += not ok
        got = data_channel(d, fp_name)
        ys, xs = np.mgrid[0:got.shape[0], 0:got.shape[1]]
        at = np.stack([xs, ys, np.ones_like(xs)], axis=-1) @ coef
        margin = REGION / 2 * max(singular[0], 1) + 2
        inside = ((at[..., 0] > margin) & (at[..., 0] < SIZE - 1 - margin)
                  & (at[..., 1] > margin) & (at[..., 1] < SIZE - 1 - margin) & np.isfinite(got))

        def diff(other):
            e = (got - other)[inside]
            return math.sqrt((e ** 2).mean()), np.abs(e).max()

        rms, worst = diff(reference(source, coef, got.shape, KERNEL_WIDTH))
        ok = inside.sum() > 1000 and rms <= RMS_TOL and worst <= MAX_TOL
        print(f"  {'ok  ' if ok else 'FAIL'} {fp_name}: {inside.sum()} pixels, RMS {rms:.2e} (tolerance {RMS_TOL:g}), "
              f"worst {worst:.2e} (tolerance {MAX_TOL:g}) against reproject width {KERNEL_WIDTH}")
        failures += not ok
        for width in (1.0, 1.6):
            rms_w, _ = diff(reference(source, coef, got.shape, width))
            ok = rms_w >= DISCRIMINATION * RMS_TOL
            print(f"  {'ok  ' if ok else 'FAIL'} {fp_name}: against width {width} instead, RMS {rms_w:.2e} "
                  f"(must be at least {DISCRIMINATION * RMS_TOL:g})")
            failures += not ok
        if nn_name:
            near = data_channel(d, nn_name)
            e = (near - reference(source, coef, got.shape, KERNEL_WIDTH))[inside & np.isfinite(near)]
            rms_n = math.sqrt((e ** 2).mean())
            ok = rms_n >= DISCRIMINATION * RMS_TOL
            print(f"  {'ok  ' if ok else 'FAIL'} {nn_name}: footprint off, RMS {rms_n:.2e} against reproject "
                  f"(must be at least {DISCRIMINATION * RMS_TOL:g})")
            failures += not ok
    return 1 if failures else 0


def main(argv: list[str]) -> int:
    commands = {"prepare": prepare, "states": states, "check": check}
    if len(argv) != 2 or argv[0] not in commands:
        print(__doc__)
        return 2
    return commands[argv[0]](Path(argv[1]))


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
