#!/usr/bin/env python3
"""Expected values for the HS-14 (analysis tools) audit: Hs14AuditCheck reads them.

Writes into extra/test/data/:
  hs14-lasco-date.fits     a small synthetic frame dated the LASCO way: DATE-OBS '2026/01/02' and
                           TIME-OBS '03:30:00.000', no DATE-AVG
  hs14-inf-frame.fits      timeheight-frame-0.fits with +Inf and -Inf written into some pixels
  hs14-exptime-{0,1}.fits  two synthetic frames in DN, EXPTIME 2 s and 4 s, one of them with zeros
  hs14-audit-expected.json the expected values

Everything here is computed without Studio's code, and by a different route than
make_timeheight_fixtures.py where one exists:

  - Plane-of-sky distance by geometry, not by formula: sunpy places points along each pixel's line
    of sight (Helioprojective with the header's own observer), transforms them to Heliocentric
    (z toward the observer), and the point where z = 0 is the intersection with the plane through
    Sun centre perpendicular to the observer-Sun line. Its distance from Sun centre, in km, is
    what a speed in km/s is made of. Studio's km is height_rsun * R; the check compares the two.
  - Pixel positions from sunpy.map's WCS (astropy.wcs) on real headers of seven instruments,
    including ZPN and AZP projections.
  - Position angle from sunpy: the angle of the Heliocentric (x, y) of the point, from +y through
    -x (solar east), so it does not share the atan2 of Studio or of the earlier oracle.
  - Statistics on the real AIA sample with astropy's own decompression and BLANK/BZERO/BSCALE.
  - Fits with scipy.optimize.curve_fit (Levenberg-Marquardt, absolute_sigma=False), not lstsq.

Run from the repository root with numpy, astropy, sunpy and scipy installed:
  python3 extra/tools/make_hs14_audit_fixtures.py
"""

import json
import pathlib
import warnings

import numpy as np
from astropy import units as u
from astropy.coordinates import SkyCoord, angular_separation
from astropy.io import fits
from astropy.time import Time
from astropy.wcs import WCS

warnings.filterwarnings("ignore")

import scipy  # noqa: E402
import sunpy  # noqa: E402
import sunpy.map  # noqa: E402
from scipy.optimize import curve_fit  # noqa: E402
from sunpy.coordinates import frames  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parents[2]
DATA = ROOT / "extra" / "test" / "data"

REAL = [
    "20241224_194245_d4c2A.fts",
    "20250622_000831_s4h1A.fts",
    "CCOR2_1A_20260902T211514_V00_NC.fits",
    "PUNCH_L3_CAM_20260425001600_v0k.fits",
    "psp_L3_wispr_20231227T150508_V1_1211.fits",
    "sample.171.fits",
    "solo_L2_eui-fsi174-image_20251002T150055171_V00.fits",
]
# fractions of (width, height): pixel (col, row) = (int(fx * (w - 1)), int(fy * (h - 1)))
FRACTIONS = [(0.5, 0.95), (0.1, 0.5), (0.9, 0.3), (0.25, 0.25), (0.8, 0.85), (0.62, 0.41)]


def image_hdu(path):
    with fits.open(path) as hl:
        for hdu in hl:
            if hdu.data is not None and getattr(hdu.data, "ndim", 0) >= 2:
                hdu.verify("silentfix")  # one fixture has a card astropy cannot parse as written (OSCNMEAN)
                return hdu.header.copy(), hdu.data.astype(np.float64)
    raise ValueError(path)


def load_map(name):
    """The first image HDU as a sunpy map (PUNCH files also hold an uncertainty image)."""
    h, data = image_hdu(DATA / name)
    return sunpy.map.Map(data, h)


def plane_of_sky_km(hpc):
    """Distance from Sun centre, km, where the line of sight of hpc crosses the plane z = 0 (Heliocentric)."""
    d1, d2 = 0.5 * u.AU, 1.5 * u.AU  # any two distances along the ray: the ray is a straight line
    pts = []
    for d in (d1, d2):
        c = SkyCoord(hpc.Tx, hpc.Ty, distance=d, frame=hpc.frame)
        hc = c.transform_to(frames.Heliocentric(observer=hpc.observer, obstime=hpc.obstime))
        pts.append(np.array([hc.x.to_value(u.km), hc.y.to_value(u.km), hc.z.to_value(u.km)]))
    p1, p2 = pts
    s = p1[2] / (p1[2] - p2[2])  # z = 0
    p = p1 + s * (p2 - p1)
    pa = np.degrees(np.arctan2(-p[0], p[1])) % 360.0  # from +y (north) through -x (east)
    return float(np.hypot(p[0], p[1])), float(pa)


def geometry():
    out = []
    for name in REAL:
        m = load_map(name)
        h, w = m.data.shape
        rows = []
        for fx, fy in FRACTIONS:
            col, row = int(fx * (w - 1)), int(fy * (h - 1))
            hpc = m.pixel_to_world(col * u.pix, row * u.pix)
            km, pa = plane_of_sky_km(hpc)
            rows.append({"col": col, "row": row, "txArcsec": float(hpc.Tx.to_value(u.arcsec)),
                         "tyArcsec": float(hpc.Ty.to_value(u.arcsec)), "paDeg": pa, "planeOfSkyKm": km})
        out.append({"file": name, "dsunM": float(m.dsun.to_value(u.m)), "pixels": rows})
    return out


def header_times():
    """The time each real file's header gives, by the documented rule: DATE-AVG, then DATE-OBS."""
    out = []
    for name in REAL:
        h, _ = image_hdu(DATA / name)
        key = "DATE-AVG" if "DATE-AVG" in h else "DATE-OBS"
        t = Time(h[key].rstrip("Z"), format="isot", scale="utc")
        out.append({"file": name, "key": key, "unixMs": int(round(t.unix * 1000)),
                    "dateObsMinusAvgS": float((Time(h["DATE-OBS"].rstrip("Z"), format="isot", scale="utc") - t).to_value(u.s))})
    return out


def synthetic_header(date_obs=None, time_obs=None, date_avg=None, bunit="MSB", exptime=None):
    h = fits.Header()
    h["CTYPE1"], h["CTYPE2"] = "HPLN-TAN", "HPLT-TAN"
    h["CUNIT1"], h["CUNIT2"] = "arcsec", "arcsec"
    h["CRPIX1"], h["CRPIX2"] = 16.5, 16.5
    h["CRVAL1"], h["CRVAL2"] = 0.0, 0.0
    h["CDELT1"], h["CDELT2"] = 240.0, 240.0
    h["RSUN_ARC"] = 960.0
    if date_obs:
        h["DATE-OBS"] = date_obs
    if time_obs:
        h["TIME-OBS"] = time_obs
    if date_avg:
        h["DATE-AVG"] = date_avg
    if exptime is not None:
        h["EXPTIME"] = exptime
    h["BUNIT"] = bunit
    h["INSTRUME"] = "SYNTHETIC"
    return h


def write_synthetics():
    n = 32
    yy, xx = np.mgrid[0:n, 0:n]
    base = (1.0 + 0.01 * xx + 0.02 * yy).astype(np.float32)
    fits.writeto(DATA / "hs14-lasco-date.fits", base, synthetic_header("2026/01/02", "03:30:00.000"), overwrite=True)
    inf = fits.getdata(DATA / "timeheight-frame-0.fits").astype(np.float32)
    hdr = fits.getheader(DATA / "timeheight-frame-0.fits")
    inf_pix = [(30, 50), (31, 50), (20, 45), (40, 40)]
    for r, c in inf_pix[:2]:
        inf[r, c] = np.inf
    for r, c in inf_pix[2:]:
        inf[r, c] = -np.inf
    fits.writeto(DATA / "hs14-inf-frame.fits", inf, hdr, overwrite=True)
    d0 = base * 100
    d1 = base * 200
    d1[:, :8] = 0.0  # a block written as 0: no data, the way PUNCH L3 and AIA corners do it
    fits.writeto(DATA / "hs14-exptime-0.fits", d0, synthetic_header(date_avg="2026-01-02T04:00:00.000", bunit="DN", exptime=2.0), overwrite=True)
    fits.writeto(DATA / "hs14-exptime-1.fits", d1, synthetic_header(date_avg="2026-01-02T04:01:00.000", bunit="DN", exptime=4.0), overwrite=True)
    return {"lascoDate": {"file": "hs14-lasco-date.fits",
                          "unixMs": int(round(Time("2026-01-02T03:30:00.000", format="isot", scale="utc").unix * 1000))},
            "inf": {"file": "hs14-inf-frame.fits", "pixels": [list(p) for p in inf_pix]},
            "exptime": {"files": ["hs14-exptime-0.fits", "hs14-exptime-1.fits"], "zerosInFrame1": int((d1 == 0).sum())}}


def inf_region():
    """Rectangle statistics of hs14-inf-frame.fits with infinities and NaN left out (finite values only)."""
    path = DATA / "hs14-inf-frame.fits"
    h, data = image_hdu(path)
    w = WCS(h)
    rows, cols = np.mgrid[0:data.shape[0], 0:data.shape[1]]
    lon, lat = w.wcs_pix2world(cols, rows, 0)
    tx = ((lon + 180.0) % 360.0 - 180.0) * 3600
    ty = lat * 3600
    region = {"shape": "rectangle", "tx_min": -3000.0, "tx_max": 4000.0, "ty_min": -2500.0, "ty_max": 3500.0}
    mask = (tx >= region["tx_min"]) & (tx <= region["tx_max"]) & (ty >= region["ty_min"]) & (ty <= region["ty_max"])
    v = data[mask & np.isfinite(data)]
    return {"region": region, "pixels": int(mask.sum()), "valid": int(v.size), "infInRegion": int((mask & np.isinf(data)).sum()),
            "mean": float(v.mean()), "median": float(np.median(v)), "total": float(v.sum()), "min": float(v.min()),
            "max": float(v.max()), "std": float(v.std(ddof=0))}


def aia_regions():
    """Statistics of the real AIA sample in two sky regions, astropy decoding, sunpy WCS."""
    name = "sample.171.fits"
    h, data = image_hdu(DATA / name)  # astropy applies BZERO, BSCALE and BLANK
    m = load_map(name)
    rows, cols = np.mgrid[0:data.shape[0], 0:data.shape[1]]
    hpc = m.pixel_to_world(cols * u.pix, rows * u.pix)
    tx, ty = hpc.Tx.to_value(u.arcsec), hpc.Ty.to_value(u.arcsec)
    regions = [
        {"shape": "circle", "tx": -250.0, "ty": 180.0, "radius": 150.0},
        {"shape": "rectangle", "tx_min": 850.0, "tx_max": 1150.0, "ty_min": -300.0, "ty_max": 200.0},
    ]
    out = []
    for r in regions:
        if r["shape"] == "circle":
            sep = angular_separation(np.radians(r["tx"] / 3600), np.radians(r["ty"] / 3600),
                                     np.radians(tx / 3600), np.radians(ty / 3600))
            mask = np.degrees(np.asarray(sep)) * 3600 <= r["radius"]
        else:
            mask = (tx >= r["tx_min"]) & (tx <= r["tx_max"]) & (ty >= r["ty_min"]) & (ty <= r["ty_max"])
        v = data[mask & np.isfinite(data)]
        out.append({"region": r, "pixels": int(mask.sum()), "valid": int(v.size), "zeros": int((v == 0).sum()),
                    "mean": float(v.mean()), "median": float(np.median(v)), "total": float(v.sum()), "min": float(v.min()),
                    "max": float(v.max()), "std": float(v.std(ddof=0))})
    return {"file": name, "regions": out}


def cor2_map():
    """A time-height column of the real COR2 frame (DN as stored; SECCHI's OFFSET card is not subtracted)."""
    name = "20241224_194245_d4c2A.fts"
    spec = {"paFrom": 60.0, "paTo": 120.0, "hMin": 2.5, "hMax": 15.0, "bins": 25, "axis": "RSUN"}
    h, data = image_hdu(DATA / name)
    m = load_map(name)
    rows, cols = np.mgrid[0:data.shape[0], 0:data.shape[1]]
    hpc = m.pixel_to_world(cols * u.pix, rows * u.pix)
    lon, lat = hpc.Tx.to_value(u.rad), hpc.Ty.to_value(u.rad)
    # plane-of-sky distance in solar radii of the header's apparent radius, as validated pixel by
    # pixel against the sunpy ray-plane intersection in geometry(): D tan(e) / (D sin(alpha))
    elong = np.asarray(angular_separation(0, 0, lon, lat))
    height = np.tan(elong) / np.sin(np.radians(h["RSUN"] / 3600.0))
    pa = (np.degrees(np.arctan2(-np.sin(lon) * np.cos(lat), np.sin(lat)))) % 360.0
    inside = (pa >= spec["paFrom"]) & (pa <= spec["paTo"])
    width = (spec["hMax"] - spec["hMin"]) / spec["bins"]
    b = np.floor((height - spec["hMin"]) / width).astype(int)
    ok = inside & (height >= spec["hMin"]) & (height < spec["hMax"]) & np.isfinite(data)
    mean, count = [], []
    for k in range(spec["bins"]):
        sel = ok & (b == k)
        count.append(int(sel.sum()))
        mean.append(float(data[sel].mean()) if sel.any() else None)
    return {"file": name, "spec": spec, "mean": mean, "count": count}


def punch_zeros():
    """How many pixels of PUNCH's wedge are exactly 0 (no data) at the window's default 2 to 15 R_sun."""
    name = "PUNCH_L3_CAM_20260425001600_v0k.fits"
    h, data = image_hdu(DATA / name)
    m = load_map(name)
    rows, cols = np.mgrid[0:data.shape[0]:4, 0:data.shape[1]:4]  # every 4th pixel: the fraction only
    hpc = m.pixel_to_world(cols * u.pix, rows * u.pix)
    lon, lat = hpc.Tx.to_value(u.rad), hpc.Ty.to_value(u.rad)
    elong = np.asarray(angular_separation(0, 0, lon, lat))
    height = np.tan(elong) / np.sin(np.radians(h["RSUN_ARC"] / 3600.0))
    sub = data[::4, ::4]
    sel = (height >= 2) & (height < 15)
    return {"file": name, "zeroFraction2to15": float((sub[sel] == 0).mean()), "note": "every 4th pixel in each axis"}


def reader():
    """What astropy decodes from the two quantized float fixtures, for FitsExport's physical reader."""
    _, ccor = image_hdu(DATA / "CCOR2_1A_20260902T211514_V00_NC.fits")
    _, punch = image_hdu(DATA / "PUNCH_L3_CAM_20260425001600_v0k.fits")
    pixels = [(1200, 1500), (1953, 2271), (3208, 556), (2048, 2048), (0, 0)]  # (x, y); the last two are written as 0
    return {"ccorNaN": int(np.isnan(ccor).sum()),
            "punch": [{"x": x, "y": y, "value": float(punch[y, x])} for x, y in pixels]}


def kinematics():
    """A CME-like track: heights in R_sun from v = 800 km/s, a = -20 m/s^2, uneven times, seeded noise."""
    rsun_km = 695700.0
    rng = np.random.default_rng(20261216)
    t = np.array([0, 720, 1380, 2160, 2880, 3600, 4380, 5040, 5760], float)
    v = 800.0 / rsun_km
    a = -20.0 / 1000.0 / rsun_km
    h = 3.0 + v * t + a * t * t / 2 + rng.normal(0, 0.05, t.size)
    t0 = t.mean()
    out = []
    for order in (1, 2):
        if order == 1:
            f = lambda tt, h0, v1: h0 + v1 * (tt - t0)  # noqa: E731
            p0 = [h.mean(), 1e-3]
        else:
            f = lambda tt, h0, v1, a1: h0 + v1 * (tt - t0) + a1 * (tt - t0) ** 2 / 2  # noqa: E731
            p0 = [h.mean(), 1e-3, 0.0]
        popt, pcov = curve_fit(f, t, h, p0=p0, absolute_sigma=False)
        sig = np.sqrt(np.diag(pcov))
        out.append({"order": order, "t": t.tolist(), "h": h.tolist(), "rsunKm": rsun_km, "t0": float(t0),
                    "vKms": float(popt[1] * rsun_km), "sigmaVKms": float(sig[1] * rsun_km),
                    "aMs2": float(popt[2] * rsun_km * 1000) if order == 2 else 0.0,
                    "sigmaAMs2": float(sig[2] * rsun_km * 1000) if order == 2 else None})
    return {"truth": {"vKms": 800.0, "aMs2": -20.0, "noiseRsun": 0.05}, "fits": out}


def main():
    doc = {
        "note": "Written by extra/tools/make_hs14_audit_fixtures.py with numpy " + np.__version__ + ", astropy "
                + __import__("astropy").__version__ + ", sunpy " + sunpy.__version__ + ", scipy " + scipy.__version__
                + "; values computed, not measured.",
        "geometry": geometry(),
        "times": header_times(),
        "synthetic": write_synthetics(),
        "aia": aia_regions(),
        "cor2Map": cor2_map(),
        "punchZeros": punch_zeros(),
        "reader": reader(),
        "kinematics": kinematics(),
    }
    doc["infRegion"] = inf_region()
    (DATA / "hs14-audit-expected.json").write_text(json.dumps(doc, indent=1) + "\n")


if __name__ == "__main__":
    main()
