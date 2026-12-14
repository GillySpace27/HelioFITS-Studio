#!/usr/bin/env python3
"""Write extra/test/data/block-mean-numpy.json, the numpy reference BlockMeanCheck compares to.

The input is a 37 x 29 float32 grid (neither side a multiple of 2, 4 or 16, so every factor has
partial edge blocks) of a smooth pattern with missing pixels placed on purpose:

- a 4 x 4 block at (8, 8) entirely NaN, so it is missing at factors 2 and 4;
- exactly half of the 2 x 2 block at (20, 4) NaN, which the half rule keeps;
- three of the 2 x 2 block at (24, 4) NaN, which it drops;
- one +inf and one -inf, which count as missing like NaN.

The reference: pad with NaN to a multiple of f, reshape, nanmean over each block in float64, and
mark a block missing when fewer than half of its pixels inside the grid are finite. Factor 1 is no
reduction at all: the grid itself, infinities included. Values are
written as float32 rounded to decimal with repr, NaN as null.

Usage: python3 extra/test/make_block_mean_fixture.py [out.json]
"""

import json
import sys
from pathlib import Path

import numpy as np

W, H = 37, 29
FACTORS = (1, 2, 4, 16)


def grid() -> np.ndarray:
    y, x = np.mgrid[0:H, 0:W]
    a = (100.0 + 50.0 * np.sin(x / 3.1) * np.cos(y / 4.7) + 0.37 * x * y).astype(np.float32)
    a[8:12, 8:12] = np.nan
    a[4, 20] = a[5, 21] = np.nan
    a[4, 24] = a[4, 25] = a[5, 24] = np.nan
    a[15, 30] = np.inf
    a[20, 3] = -np.inf
    return a


def block_mean(a: np.ndarray, f: int) -> np.ndarray:
    if f == 1:  # no reduction: the grid as it is, infinities and all
        return a
    h, w = a.shape
    oh, ow = -(-h // f), -(-w // f)
    pad = np.full((oh * f, ow * f), np.nan, dtype=np.float64)
    pad[:h, :w] = a
    pad[~np.isfinite(pad)] = np.nan
    inside = np.zeros((oh * f, ow * f), dtype=bool)
    inside[:h, :w] = True
    blocks = pad.reshape(oh, f, ow, f)
    valid = np.isfinite(blocks).sum(axis=(1, 3))
    count = inside.reshape(oh, f, ow, f).sum(axis=(1, 3))
    with np.errstate(invalid="ignore", divide="ignore"):
        mean = np.nansum(blocks, axis=(1, 3)) / valid
    mean[2 * valid < count] = np.nan
    return mean.astype(np.float32)


def encode(a: np.ndarray) -> list:
    out = []
    for v in a.ravel().tolist():
        if np.isnan(v):
            out.append(None)
        elif np.isinf(v):
            out.append("inf" if v > 0 else "-inf")
        else:
            out.append(repr(float(np.float32(v))))
    return out


def main() -> int:
    out = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).parent / "data" / "block-mean-numpy.json"
    a = grid()
    doc = {
        "about": "numpy reference for BlockMean; written by extra/test/make_block_mean_fixture.py",
        "width": W, "height": H, "input": encode(a),
        "means": {str(f): {"width": -(-W // f), "height": -(-H // f), "values": encode(block_mean(a, f))} for f in FACTORS},
    }
    out.write_text(json.dumps(doc, separators=(",", ":")) + "\n", encoding="utf-8")
    print(f"wrote {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
