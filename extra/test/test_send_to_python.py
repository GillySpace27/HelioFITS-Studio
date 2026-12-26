#!/usr/bin/env python3
"""Run the code Send to Python puts on the clipboard, with sunpy, on the exports PythonHandoffCheck wrote.

    python3 extra/test/test_send_to_python.py          # extra/test-classes/python-handoff/

Each folder there holds a real export, its snippet.py and an expect.json. The code is run exactly as it
would be pasted. It must open every frame in the expected order, and where Studio shows LASCO without
its background, the array the code calls `shown` must be what Studio's own decoder draws.
Needs sunpy[map]; without it this prints SKIP and proves nothing.
"""

from __future__ import annotations

import contextlib
import io
import json
import runpy
import sys
import warnings
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
EXPORTS = ROOT / "extra" / "test-classes" / "python-handoff"
CASES = ("movie", "single", "lasco", "lasco-single", "lasco-refused", "own")


def main() -> int:
    try:
        import numpy as np
        import sunpy
        import sunpy.map
    except ImportError as exc:
        print(f"SKIP: {exc} (pip install 'sunpy[map]')")
        return 0
    print(f"sunpy {sunpy.__version__}")
    failures = 0

    def expect(what: str, ok: bool) -> None:
        nonlocal failures
        print(("  ok   " if ok else "  FAIL ") + what)
        failures += not ok

    opened: list[str] = []
    real = sunpy.map.Map

    def recording(path, *args, **kwargs):
        opened.append(Path(path).name)
        return real(path, *args, **kwargs)

    sunpy.map.Map = recording
    for case in CASES:
        folder = EXPORTS / case
        wanted = json.loads((folder / "expect.json").read_text(encoding="utf-8"))
        opened.clear()
        out = io.StringIO()
        with warnings.catch_warnings(), contextlib.redirect_stdout(out):
            warnings.simplefilter("ignore")
            names = runpy.run_path(str(folder / "snippet.py"))
        expect(f"{case}: the code opens every frame in time order: {opened}", opened == wanted["files"])
        expect(f"{case}: m is one map of the last frame", isinstance(names["m"], sunpy.map.GenericMap)
               and names["m"].data.dtype.itemsize == 8 and names["m"].data.shape == (16, 16))
        if len(wanted["files"]) > 1:
            expect(f"{case}: it prints one line per frame", len(out.getvalue().splitlines()) == len(wanted["files"]))
        if wanted["shown"] is None:
            expect(f"{case}: and makes no second array", "shown" not in names)
        else:
            drawn = np.array(wanted["shown"]).reshape(16, 16)
            worst = float(np.abs(names["shown"] - drawn).max())
            expect(f"{case}: shown is what Studio draws (worst difference {worst:.2g} DN/s)", worst < 1e-4)
            expect(f"{case}: and m still has the background", float(np.abs(names["m"].data - drawn).min()) > 1)
    print(f"send to python: {len(CASES)} export(s), {failures} failure(s)")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
