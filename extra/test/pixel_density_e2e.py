#!/usr/bin/env python3
"""End-to-end check of View > Show Pixel Density through a real render (launch.yml).

    pixel_density_e2e.py prepare DIR
        Writes DIR/syn.fits, a 1024 x 1024 helioprojective TAN image at 1 arcsec per pixel seen
        from 1 AU, and DIR/home/HFStudio/Settings/user.properties with the overlay switched on.
    pixel_density_e2e.py states DIR
        Reads DIR/first.exr.hfrec (the record of an -export exr of syn.fits with that home) and
        writes DIR/x1.jhv and DIR/x4.jhv: the same scene with the camera's field of view set so that
        one output pixel covers exactly 1 and exactly 4 x 4 of the image's texels, and the layer
        drawn from its full grid (Nearest sample, where Pixel sampling exists).
    pixel_density_e2e.py check DIR
        Reads the .D channel of DIR/x1.exr and DIR/x4.exr (-export exr of those states).

What is expected, and why. In the orthographic view a TAN image is sampled on its own plane
(imageOrtho.frag, SIMPLE_TAN): the texture coordinate is affine in the output pixel, so the map's
density is the same everywhere on the image. One output pixel is cameraWidth / H solar radii, with
cameraWidth = 2 d tan(fov / 2) (Camera.updateWidth, d the viewpoint's distance) and H the output
height (Transform.ortho: the camera width spans the height). One texel is D tan(CDELT) solar radii,
D the image observer's distance (DSUN_OBS). So log2 texels per output pixel is
2 log2((2 d tan(fov / 2) / H) / (D tan(CDELT))), and the states pick fov to make it 0 and 4.

Tolerances. The EXR stores half floats, and the capture's float-to-half conversion was measured
(Mesa under Xvfb, 2026-12-14, targets 0.125, 0.5, 1, 2, -1) to land exactly one half step below
each positive target and on the negative one: the shader's value sits a hair under the target and
the conversion rounds toward zero. Near 0 a half resolves far below 1e-4, so the 1:1 case is held
to 1e-4, the plan's bound. Just under 4 a half's step is 2^-9 (0.00195), so the 4x case is held to
0.002: the 1e-4 bound is not observable through the capture there.
Every pixel of the central half of the frame is checked, so a density that varies across the image
fails too. The image edge must be marked NaN (the unreliable rim), never written as a number.

Standard library only. Exit 0 on pass, 1 on a failure, 2 on bad arguments.
"""

from __future__ import annotations

import json
import math
import re
import struct
import sys
import zlib
from pathlib import Path

AU_M = 149597870700.0  # metres, IAU 2012 Resolution B2
RSUN_M = 695700000.0  # metres, IAU 2015 Resolution B3 nominal solar radius
CDELT_ARCSEC = 1.0
SIZE = 1024
HOME_REF = re.compile(r"^(file:/*)?~(?=[/\\]|$)")


def card(key: str, value) -> bytes:
    if isinstance(value, bool):
        v = f"{'T' if value else 'F':>20}"
    elif isinstance(value, str):
        v = f"'{value:<8}'"
    elif isinstance(value, int):
        v = f"{value:>20}"
    else:
        v = f"{value:>20.12E}"
    return f"{key:<8}= {v}".ljust(80).encode("ascii")


def prepare(d: Path) -> int:
    d.mkdir(parents=True, exist_ok=True)
    header = [("SIMPLE", True), ("BITPIX", -32), ("NAXIS", 2), ("NAXIS1", SIZE), ("NAXIS2", SIZE),
              ("TELESCOP", "JHV-TEST"), ("INSTRUME", "DENSITY"), ("DATE-OBS", "2026-01-01T00:00:00"),
              ("CTYPE1", "HPLN-TAN"), ("CTYPE2", "HPLT-TAN"), ("CUNIT1", "arcsec"), ("CUNIT2", "arcsec"),
              ("CDELT1", CDELT_ARCSEC), ("CDELT2", CDELT_ARCSEC),
              ("CRPIX1", SIZE / 2 + 0.5), ("CRPIX2", SIZE / 2 + 0.5), ("CRVAL1", 0.0), ("CRVAL2", 0.0),
              ("DSUN_OBS", AU_M), ("HV_DMIN", 0.0), ("HV_DMAX", 1.0)]
    head = b"".join(card(k, v) for k, v in header) + b"END".ljust(80)
    head += b" " * (-len(head) % 2880)
    rows = bytearray()
    for y in range(SIZE):  # a smooth pattern, so the layer draws something; its values do not matter here
        c = math.cos(y / 53.0)
        rows += struct.pack(f">{SIZE}f", *(0.5 + 0.4 * math.sin(x / 37.0) * c for x in range(SIZE)))
    rows += b"\0" * (-len(rows) % 2880)
    (d / "syn.fits").write_bytes(head + bytes(rows))
    settings = d / "home" / "HFStudio" / "Settings"
    settings.mkdir(parents=True, exist_ok=True)
    (settings / "user.properties").write_text("display.showPixelDensity=true\n", encoding="utf-8")
    print(f"  ok   wrote {d / 'syn.fits'} and the settings")
    return 0


def expand(node, home: str):
    if isinstance(node, dict):
        return {k: expand(v, home) for k, v in node.items()}
    if isinstance(node, list):
        return [expand(v, home) for v in node]
    if isinstance(node, str):
        m = HOME_REF.match(node)
        if m:
            prefix = m.group(1) or ""
            return prefix + (home.replace("\\", "/") if prefix else home) + node[m.end():]
    return node


def geometry(record: dict) -> tuple[float, float, int]:
    """Viewpoint distance and image observer distance in solar radii, and the output height."""
    view = record["scene"]["viewpoint"]["distanceRsun"]
    return view, AU_M / RSUN_M, record["output"]["height"]


def fov_for(target: float, view: float, observer: float, height: int) -> float:
    texel = observer * math.tan(math.radians(CDELT_ARCSEC / 3600))
    pixel = 2 ** (target / 2) * texel  # solar radii per output pixel for that density
    return 2 * math.atan(pixel * height / (2 * view))


def states(d: Path) -> int:
    record = json.loads((d / "first.exr.hfrec").read_text(encoding="utf-8"))
    view, observer, height = geometry(record)
    scene = expand(record["native"]["studio_session"]["scene"], str(d / "home"))
    cameras = [layer["data"]["camera"] for layer in scene["org.helioviewer.jhv.state"]["layers"]
               if isinstance(layer.get("data"), dict) and "camera" in layer["data"]]
    if len(cameras) != 1:
        print(f"  FAIL expected one camera in the scene, found {len(cameras)}")
        return 1
    for name, target in (("x1", 0.0), ("x4", 4.0)):
        cameras[0]["fov"] = fov_for(target, view, observer, height)
        cameras[0]["translation"] = [0, 0]
        # the full grid: under Pixel sampling's Block mean (plan D) Auto would average the texture
        # down to about one texel per output pixel, and the overlay counts the texture's texels
        for layer in scene["org.helioviewer.jhv.state"].get("imageLayers", []):
            if isinstance(layer.get("data"), dict) and "imageParams" in layer["data"]:
                layer["data"]["imageParams"]["pixelSampling"] = "Nearest"
        (d / f"{name}.jhv").write_text(json.dumps(scene), encoding="utf-8")
        print(f"  ok   {name}.jhv: fov {cameras[0]['fov']:.9g} rad for log2 density {target:g} "
              f"(viewpoint {view:.6f}, observer {observer:.6f} solar radii, {height} px high)")
    return 0


def cstr(b: bytes, i: int) -> tuple[str, int]:
    j = b.index(0, i)
    return b[i:j].decode("latin-1"), j + 1


def read_exr(path: Path) -> tuple[int, int, dict[str, list[float]]]:
    """Single-part scanline EXR, half channels, ZIP or no compression: what ExrWriter writes."""
    b = path.read_bytes()
    i, names, window = 8, [], None
    while b[i] != 0:
        name, i = cstr(b, i)
        _, i = cstr(b, i)
        size = struct.unpack_from("<i", b, i)[0]
        i += 4
        v = b[i:i + size]
        if name == "channels":
            k = 0
            while v[k] != 0:
                n, k = cstr(v, k)
                if struct.unpack_from("<i", v, k)[0] != 1:
                    raise ValueError(f"channel {n} is not half")
                k += 16
                names.append(n)
        elif name == "dataWindow":
            window = struct.unpack_from("<4i", v)
        i += size
    i += 1
    w, h = window[2] - window[0] + 1, window[3] - window[1] + 1
    offsets = struct.unpack_from(f"<{(h + 15) // 16}q", b, i)
    out = {n: [0.0] * (w * h) for n in names}
    for off in offsets:
        y, size = struct.unpack_from("<ii", b, off)
        body = b[off + 8:off + 8 + size]
        lines = min(16, h - y)
        if len(body) != lines * len(names) * 2 * w:
            t = bytearray(zlib.decompress(body))
            for k in range(1, len(t)):
                t[k] = (t[k] + t[k - 1] - 128) & 0xFF
            body = bytearray(len(t))
            body[0::2] = t[:(len(t) + 1) // 2]
            body[1::2] = t[(len(t) + 1) // 2:]
        p = 0
        for line in range(lines):
            for n in names:
                out[n][(y + line) * w:(y + line + 1) * w] = struct.unpack_from(f"<{w}e", body, p)
                p += 2 * w
    return w, h, out


def check(d: Path) -> int:
    failures = 0
    for name, target, tolerance in (("x1", 0.0, 1e-4), ("x4", 4.0, 0.002)):
        w, h, channels = read_exr(d / f"{name}.exr")
        density = [n for n in channels if n.endswith(".D")]
        if len(density) != 1:
            print(f"  FAIL {name}.exr has no single .D channel: {sorted(channels)}")
            failures += 1
            continue
        D, A = channels[density[0]], channels[density[0][:-2] + ".A"]
        centre = D[(h // 2) * w + w // 2]
        inner = [D[y * w + x] for y in range(h // 4, 3 * h // 4) for x in range(w // 4, 3 * w // 4)
                 if A[y * w + x] > 0]
        numbers = [v for v in inner if not math.isnan(v)]
        worst = max((abs(v - target) for v in numbers), default=float("nan"))
        ok = len(numbers) > 0 and worst <= tolerance
        print(f"  {'ok  ' if ok else 'FAIL'} {name}: centre {centre!r}, {len(numbers)} pixels of the central half "
              f"within {worst:.3g} of {target:g} (tolerance {tolerance:g})")
        failures += not ok
        nans = sum(1 for v in D if math.isnan(v))
        print(f"  {'ok  ' if nans else 'FAIL'} {name}: {nans} rim pixels are NaN")
        failures += not nans
    return 1 if failures else 0


def main(argv: list[str]) -> int:
    commands = {"prepare": prepare, "states": states, "check": check}
    if len(argv) != 2 or argv[0] not in commands:
        print(__doc__)
        return 2
    return commands[argv[0]](Path(argv[1]))


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
