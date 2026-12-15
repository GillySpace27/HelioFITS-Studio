#!/usr/bin/env python3
"""Write the time-height fixtures and their expected values (HS-14).

Writes into extra/test/data/:
  timeheight-frame-0.fits, -1.fits, -2.fits  three synthetic 64 x 64 coronagraph-like frames
  timeheight-expected.json                   what TimeHeightStackCheck, HeightTimeFitCheck and
                                             RegionStatsCheck compare to

The expected values are computed here, independently of Studio's code: pixel positions with
astropy.wcs, elongation with astropy.coordinates.angular_separation, position angle with
astropy.coordinates.position_angle (east of north with longitude increasing, so the solar position
angle, counter-clockwise through solar east at -Tx, is 360 minus it), and the fits with
numpy.linalg.lstsq plus the covariance s^2 (X^T X)^-1.

Run from the repository root: python3 extra/tools/make_timeheight_fixtures.py
Needs numpy and astropy.
"""

import json
import pathlib

import numpy as np
from astropy import units as u
from astropy.coordinates import angular_separation, position_angle
from astropy.io import fits
from astropy.wcs import WCS

ROOT = pathlib.Path(__file__).resolve().parents[2]
DATA = ROOT / "extra" / "test" / "data"

N = 64
RSUN_ARC = 960.0
CDELT = 120.0  # arcsec per pixel: 0.125 apparent solar radius
ROT = np.radians(30.0)
TIMES = ["2026-01-02T03:00:00.000", "2026-01-02T03:10:00.000", "2026-01-02T03:20:00.000"]
FRONTS = [1.5, 2.0, 2.5]  # R_sun, plane-of-sky, at each frame: 0.5 R_sun per 600 s
SPEC = {"paFrom": 60.0, "paTo": 120.0, "hMin": 1.0, "hMax": 4.0, "bins": 12, "axis": "RSUN"}
COR2 = "20241224_194245_d4c2A.fts"


def header(i):
    h = fits.Header()
    h["CTYPE1"], h["CTYPE2"] = "HPLN-TAN", "HPLT-TAN"
    h["CUNIT1"], h["CUNIT2"] = "arcsec", "arcsec"
    h["CRPIX1"], h["CRPIX2"] = 33.3, 32.6  # off the bin edges
    h["CRVAL1"], h["CRVAL2"] = 30.0, -20.0
    h["CDELT1"], h["CDELT2"] = CDELT, CDELT
    h["PC1_1"], h["PC1_2"] = np.cos(ROT), -np.sin(ROT)
    h["PC2_1"], h["PC2_2"] = np.sin(ROT), np.cos(ROT)
    h["RSUN_ARC"] = RSUN_ARC
    h["DATE-OBS"] = TIMES[i]
    h["DATE-AVG"] = TIMES[i]
    h["BUNIT"] = "MSB"
    h["INSTRUME"] = "SYNTHETIC"
    return h


def sky(h, shape):
    """Per pixel (row, col): elongation (rad), solar position angle (deg), plane-of-sky height (R_sun)."""
    w = WCS(h)
    rows, cols = np.mgrid[0:shape[0], 0:shape[1]]
    lon, lat = w.wcs_pix2world(cols, rows, 0)  # degrees
    lon = np.radians((lon + 180.0) % 360.0 - 180.0)  # astropy gives [0, 360)
    lat = np.radians(lat)
    elong = u.Quantity(angular_separation(0, 0, lon, lat), u.rad).to_value(u.rad)
    pa = (360.0 - u.Quantity(position_angle(0, 0, lon, lat), u.rad).to_value(u.deg)) % 360.0
    rsun = h.get("RSUN_ARC", h.get("RSUN_OBS", h.get("RSUN")))
    height = np.tan(elong) / np.sin(np.radians(rsun / 3600.0))
    return lon, lat, np.asarray(elong), np.asarray(pa), np.asarray(height)


def physical(i, h):
    _, _, _, pa, height = sky(h, (N, N))
    data = np.ones((N, N))
    wedge = (pa >= 50) & (pa <= 130)
    data[wedge & (height >= FRONTS[i] - 0.5) & (height < FRONTS[i])] = 100.0
    data[wedge & (height < FRONTS[i] - 0.5)] = 10.0 + height[wedge & (height < FRONTS[i] - 0.5)]
    data[5, 7] = np.nan
    data[10:12, 40:44] = np.nan
    # and three inside the wedge and the height range, so a NaN that is not left out shows
    target = np.argwhere((pa >= 70) & (pa <= 110) & (height > 1.2) & (height < 3.8))
    for r, c in target[:: max(1, len(target) // 3)][:3]:
        data[r, c] = np.nan
    return data


def expected_column(data, h):
    _, _, _, pa, height = sky(h, data.shape)
    lo, hi = SPEC["paFrom"], SPEC["paTo"]
    inside = (pa >= lo) & (pa <= hi)
    width = (SPEC["hMax"] - SPEC["hMin"]) / SPEC["bins"]
    b = np.floor((height - SPEC["hMin"]) / width).astype(int)
    ok = inside & (height >= SPEC["hMin"]) & (height < SPEC["hMax"]) & ~np.isnan(data)
    mean, count = [], []
    for k in range(SPEC["bins"]):
        sel = ok & (b == k)
        count.append(int(sel.sum()))
        mean.append(float(data[sel].mean()) if sel.any() else None)
    return mean, count


def write_frames():
    columns = []
    for i in range(3):
        h = header(i)
        data = physical(i, h)
        path = DATA / f"timeheight-frame-{i}.fits"
        if i == 1:  # stored as scaled integers, with BLANK, to prove the reader gives physical values
            stored = np.round((data - 10.0) / 0.5)
            stored[np.isnan(data)] = -32768
            stored = stored.astype(np.int16)
            fits.PrimaryHDU(stored, header=h).writeto(path, overwrite=True)
            with fits.open(path, mode="update", do_not_scale_image_data=True) as f:
                f[0].header["BSCALE"] = 0.5
                f[0].header["BZERO"] = 10.0
                f[0].header["BLANK"] = -32768
            data = np.where(stored == -32768, np.nan, stored * 0.5 + 10.0)
        else:
            fits.PrimaryHDU(data.astype(np.float32), header=h).writeto(path, overwrite=True)
            data = data.astype(np.float32).astype(np.float64)
        back = fits.getdata(path).astype(np.float64)
        assert np.array_equal(np.isnan(back), np.isnan(data)) and np.allclose(back[~np.isnan(back)], data[~np.isnan(data)]), path
        mean, count = expected_column(data, h)
        columns.append({"file": f"timeheight-frame-{i}.fits", "time": TIMES[i], "mean": mean, "count": count})
    return columns


REGIONS = [
    {"shape": "rectangle", "tx_min": -1500.0, "tx_max": -200.0, "ty_min": -800.0, "ty_max": 900.0},
    {"shape": "circle", "tx": -1800.0, "ty": 300.0, "radius": 700.0},
    {"shape": "sector", "pa_from": 60.0, "pa_to": 120.0, "h_min": 1.25, "h_max": 3.0},
]


def region_mask(h, region):
    lon, lat, elong, pa, height = sky(h, (N, N))
    tx, ty = np.degrees(lon) * 3600, np.degrees(lat) * 3600
    if region["shape"] == "rectangle":
        return (tx >= region["tx_min"]) & (tx <= region["tx_max"]) & (ty >= region["ty_min"]) & (ty <= region["ty_max"])
    if region["shape"] == "circle":
        c = np.radians(np.array([region["tx"], region["ty"]]) / 3600)
        sep = u.Quantity(angular_separation(c[0], c[1], lon, lat), u.rad).to_value(u.deg) * 3600
        return sep <= region["radius"]
    return (pa >= region["pa_from"]) & (pa <= region["pa_to"]) & (height >= region["h_min"]) & (height <= region["h_max"])


def region_stats():
    out = []
    for region in REGIONS:
        rows = []
        for i in range(3):
            path = DATA / f"timeheight-frame-{i}.fits"
            data = fits.getdata(path).astype(np.float64)
            mask = region_mask(fits.getheader(path), region)
            v = data[mask & ~np.isnan(data)]
            row = {"pixels": int(mask.sum()), "valid": int(v.size)}
            if v.size:
                row.update(mean=float(v.mean()), median=float(np.median(v)), total=float(v.sum()), min=float(v.min()),
                           max=float(v.max()), std=float(v.std(ddof=0)))
            rows.append(row)
        out.append({"region": region, "frames": rows})
    return out


def cor2_geometry():
    h = fits.getheader(DATA / COR2)
    pixels = [(0, 0), (1023, 1023), (1021, 1019), (100, 1800), (2000, 50), (1500, 1500), (300, 300), (1024, 1900), (1900, 1024), (50, 1024)]
    w = WCS(h)
    out = []
    for col, row in pixels:
        lon, lat = w.wcs_pix2world([[col, row]], 0)[0]
        lon, lat = np.radians((lon + 180.0) % 360.0 - 180.0), np.radians(lat)
        elong = float(u.Quantity(angular_separation(0, 0, lon, lat), u.rad).to_value(u.rad))
        pa = float((360.0 - u.Quantity(position_angle(0, 0, lon, lat), u.rad).to_value(u.deg)) % 360.0)
        height = float(np.tan(elong) / np.sin(np.radians(h["RSUN"] / 3600.0)))
        out.append({"col": col, "row": row, "txArcsec": float(np.degrees(lon) * 3600), "tyArcsec": float(np.degrees(lat) * 3600),
                    "paDeg": pa, "elongDeg": float(np.degrees(elong)), "heightRsun": height})
    return {"file": COR2, "pixels": out}


def fit_case(t, h, order):
    t = np.asarray(t, float)
    h = np.asarray(h, float)
    t0 = t.mean()
    d = t - t0
    cols = [np.ones_like(d), d] + ([d * d / 2] if order == 2 else [])
    x = np.stack(cols, axis=1)
    c, rss, _, _ = np.linalg.lstsq(x, h, rcond=None)
    resid = h - x @ c
    n, m = x.shape
    s2 = float(resid @ resid) / (n - m)
    cov = s2 * np.linalg.inv(x.T @ x)
    sig = np.sqrt(np.diag(cov))
    return {"t": t.tolist(), "h": h.tolist(), "order": order, "t0": float(t0), "h0": float(c[0]), "v": float(c[1]),
            "a": float(c[2]) if order == 2 else 0.0, "sigmaH0": float(sig[0]), "sigmaV": float(sig[1]),
            "sigmaA": float(sig[2]) if order == 2 else None, "rms": float(np.sqrt(resid @ resid / n))}


def fits_cases():
    rng = np.random.default_rng(20261215)
    t = np.array([0, 600, 1200, 1800, 2400, 3000, 3600], float)
    lin = 2.0 + 5e-4 * t + rng.normal(0, 0.03, t.size)
    quad = 2.0 + 4e-4 * (t - 1800) + 0.5 * 2e-7 * (t - 1800) ** 2 + rng.normal(0, 0.02, t.size)
    return [fit_case(t, lin, 1), fit_case(t, quad, 2), fit_case(t, quad, 1)]


def main():
    doc = {
        "note": "Written by extra/tools/make_timeheight_fixtures.py with astropy " + __import__("astropy").__version__
                + " and numpy " + np.__version__ + "; values computed, not measured.",
        "spec": SPEC,
        "frames": write_frames(),
        "cor2": cor2_geometry(),
        "fits": fits_cases(),
        "regions": region_stats(),
    }
    (DATA / "timeheight-expected.json").write_text(json.dumps(doc, indent=1) + "\n")


if __name__ == "__main__":
    main()
