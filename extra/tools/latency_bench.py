#!/usr/bin/env python3
"""Time how long HelioFITS Studio takes to start, load a local FITS file and export it.

    extra/tools/latency_bench.py [--reps 10] [--primed] TREE [TREE_B]

TREE is a checkout after `ant jar`. With two trees the runs alternate A, B, A, B and the table says
what changed. Every run gets its own throwaway home, so nothing touches ~/HFStudio; with --primed
each tree gets one throwaway home instead, filled by an unmeasured first run and reused, which is
what a second launch sees (an empty home hides anything kept between launches). Times are
milliseconds from process start to each log line; windows appear on screen while it runs.
Needs an unlocked screen: a locked one can stall drawing.
"""
import argparse, datetime, os, pathlib, shutil, signal, statistics, subprocess, tempfile, time

FIXTURE = "extra/test/data/syn_AIA_171_2026-01-12T00-00-00_f_V3.fits"
MARKS = {"main": "started with command-line", "window": "Start main window", "plugins": "Load enabled plugins",
         "gl": "OpenGL context:", "capture": "GLFrameCapture config", "exported": "Exported "}
FLAGS = ["--enable-native-access=ALL-UNNAMED", "--add-exports=java.desktop/sun.awt=ALL-UNNAMED",
         "--add-exports=java.desktop/sun.swing=ALL-UNNAMED"]
TIMEOUT = 120


def run(tree, mode, fixture, jvm_extra, kept=None):
    home = kept or pathlib.Path(tempfile.mkdtemp(prefix="hfs-bench-"))
    (home / "e.png").unlink(missing_ok=True)
    out = home / "stdout.txt"
    args = ["-load", fixture]
    if mode == "export":
        args = ["--export", "png", "--out", str(home / "e.png")] + args
    cmd = ["java", *FLAGS, *jvm_extra, f"-Duser.home={home}", "-jar", "HFStudio.jar", *args]
    start = time.time()
    with open(out, "w") as sink:
        proc = subprocess.Popen(cmd, cwd=tree, stdout=sink, stderr=subprocess.STDOUT)
        deadline, status, usage = start + TIMEOUT, None, None
        while status is None:
            pid, code, use = os.wait4(proc.pid, os.WNOHANG)
            if pid:
                status, usage = code, use
            elif time.time() > deadline or (mode == "open" and MARKS["gl"] in out.read_text(errors="replace")):
                if mode == "open":
                    time.sleep(2)  # let the first image draw, so peak memory means something
                os.kill(proc.pid, signal.SIGKILL)
                _, _, usage = os.wait4(proc.pid, 0)
                status = "killed"
            else:
                time.sleep(0.02)
    end = time.time()
    proc.returncode = 0
    result = {}
    for line in out.read_text(errors="replace").splitlines():
        for name, text in MARKS.items():
            if text in line and name not in result and line[:2] == "20":
                stamp = datetime.datetime.strptime(line[:23], "%Y-%m-%d %H:%M:%S.%f")
                result[name] = (stamp.replace(tzinfo=datetime.timezone.utc).timestamp() - start) * 1000
    wanted = "exported" if mode == "export" else "gl"
    if wanted not in result or (mode == "export" and status != 0):
        raise SystemExit(f"{tree}: {mode} run did not reach '{wanted}' (status {status}); log kept at {out}")
    if mode == "export":
        result["total"] = (end - start) * 1000
    result["rss_MB"] = usage.ru_maxrss / (1 << 20)  # bytes on macOS
    if not kept:
        shutil.rmtree(home)
    return {f"{mode}.{k}": v for k, v in result.items()}


def mad(values):
    m = statistics.median(values)
    return statistics.median(abs(v - m) for v in values)


def main():
    p = argparse.ArgumentParser()
    p.add_argument("trees", nargs="+")
    p.add_argument("--reps", type=int, default=10)
    p.add_argument("--jvm", action="append", default=[], help="extra JVM flag for the LAST tree only")
    p.add_argument("--primed", action="store_true", help="one reused home per tree, primed by an unmeasured run")
    a = p.parse_args()
    trees = [str(pathlib.Path(t).resolve()) for t in a.trees]
    fixture = str(pathlib.Path(trees[0]) / FIXTURE)
    data = [{} for _ in trees]
    homes = [pathlib.Path(tempfile.mkdtemp(prefix="hfs-bench-")) if a.primed else None for _ in trees]
    for i, home in enumerate(homes):
        if home:  # export first: it quits by itself, so the home starts from a clean exit
            for mode in ("export", "open"):
                run(trees[i], mode, fixture, a.jvm if i == len(trees) - 1 else [], home)
    for rep in range(a.reps):
        order = list(range(len(trees)))
        for i in (order if rep % 2 == 0 else order[::-1]):
            for mode in ("open", "export"):
                for key, value in run(trees[i], mode, fixture, a.jvm if i == len(trees) - 1 else [], homes[i]).items():
                    data[i].setdefault(key, []).append(value)
    for key in data[0]:
        va = data[0][key]
        row = f"{key:18} {statistics.median(va):8.0f} ±{mad(va):4.0f}"
        if len(trees) == 2:
            vb = data[1][key]
            delta = statistics.median(vb) - statistics.median(va)
            noise = max(mad(va), mad(vb))
            real = abs(delta) >= 3 * noise and abs(delta) >= 0.05 * statistics.median(va)
            row += (f"   {statistics.median(vb):8.0f} ±{mad(vb):4.0f}   {delta:+7.0f} "
                    f"({100 * delta / statistics.median(va):+.1f}%){'  <-- real' if real else ''}")
        print(row)
    for home in filter(None, homes):
        shutil.rmtree(home)


if __name__ == "__main__":
    main()
