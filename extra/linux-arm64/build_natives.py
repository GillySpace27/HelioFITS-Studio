#!/usr/bin/env python3
"""Put together lib/jhv/jhv-natives-linux-arm64.jar, the native libraries for ARM64 Linux.

    python3 extra/linux-arm64/build_natives.py            (`ant natives` runs it on an ARM64 Linux machine)

Every library but one is a ready-made copy from the project that publishes it, fetched from the
address in natives.json (FFmpeg: extra/ffmpeg/ffmpeg.json) and refused unless its SHA-256 matches.
OpenJPEG publishes no ARM64 Linux build, so it is compiled here from its pinned commit, which needs
git, cmake and a C compiler. On an x86-64 Linux machine, aarch64-linux-gnu-gcc is used instead.

One jar holds them all, LWJGL's, SQLite's and FlatLaf's included, so nothing for this platform is
kept in git and no other package grows. Python 3.10 or later, standard library only.
"""
import hashlib
import json
import platform
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
JAR = ROOT / "lib/jhv/jhv-natives-linux-arm64.jar"
sys.path.insert(0, str(ROOT / "extra/ffmpeg"))
import update_ffmpeg  # noqa: E402

FFMPEG_MEMBER = "jhv/linux-arm64/ffmpeg"
EM_AARCH64 = 183
CROSS_COMPILER = "aarch64-linux-gnu-gcc"


def fetch(url, sha256, tries=5):
    """The bytes at url, checked. Maven Central answers 429 to a burst, so wait and ask again."""
    for attempt in range(1, tries + 1):
        try:
            request = urllib.request.Request(url, headers={"User-Agent": "HFStudio-natives"})
            with urllib.request.urlopen(request, timeout=120) as response:
                data = response.read()
            break
        except (urllib.error.URLError, TimeoutError, ConnectionError) as error:
            if attempt == tries or getattr(error, "code", 0) == 404:
                raise ValueError(f"{url}: {error}") from error
            time.sleep(5 * attempt)
    got = hashlib.sha256(data).hexdigest()
    if got != sha256:
        raise ValueError(f"{url}: SHA-256 is {got}, expected {sha256}")
    return data


def check_elf(name, data):
    """Refuse anything that is not a 64-bit little-endian ARM ELF file."""
    if data[:6] != b"\x7fELF\x02\x01" or int.from_bytes(data[18:20], "little") != EM_AARCH64:
        raise ValueError(f"{name} is not an ARM64 ELF file")


def is_native(name):
    return name == FFMPEG_MEMBER or name.endswith(".so")


def check_versions(pins, root):
    """The Java half of each library is in lib/. A native from another version must not slip in beside it."""
    for item in pins["downloads"]:
        if "matches" in item and not (root / item["matches"]).is_file():
            raise ValueError(f"natives.json pins {item['what']} {item['version']}, but {item['matches']} is not there: "
                             "update the pin with the jar")


def collect(item, data, scratch):
    """The jar entries one download supplies, as {name: bytes}."""
    if "member" in item:
        return {item["member"]: data}
    archive = scratch / "download.jar"
    archive.write_bytes(data)
    with zipfile.ZipFile(archive) as source:
        found = {name: source.read(name) for name in source.namelist()
                 if not name.endswith("/") and name.startswith(tuple(item["prefix"]))}
    if not any(is_native(name) for name in found):
        raise ValueError(f"{item['url']} holds no library under {item['prefix']}")
    return found


def ffmpeg(scratch):
    build = update_ffmpeg.load_manifest(update_ffmpeg.MANIFEST)["builds"]["linux-arm64"]
    archive = scratch / "ffmpeg.archive"
    archive.write_bytes(fetch(build["url"], build["archive_sha256"]))
    binary = update_ffmpeg.read_binary(archive, build)
    update_ffmpeg.verify_binary(binary, build)
    return binary


def openjpeg(pin, scratch):
    source, build = scratch / "openjpeg", scratch / "openjpeg-build"
    source.mkdir()

    def run(*command):
        subprocess.run(command, check=True, stdout=subprocess.DEVNULL)

    run("git", "init", "-q", str(source))
    run("git", "-C", str(source), "fetch", "-q", "--depth", "1", pin["repository"], pin["commit"])
    run("git", "-C", str(source), "checkout", "-q", "FETCH_HEAD")
    options = ["-DCMAKE_BUILD_TYPE=Release", "-DBUILD_SHARED_LIBS=ON", "-DBUILD_STATIC_LIBS=OFF", "-DBUILD_CODEC=OFF"]
    if platform.machine() != "aarch64":
        if not shutil.which(CROSS_COMPILER):
            raise ValueError(f"not an ARM64 machine, and {CROSS_COMPILER} is not installed")
        options += ["-DCMAKE_SYSTEM_NAME=Linux", "-DCMAKE_SYSTEM_PROCESSOR=aarch64", f"-DCMAKE_C_COMPILER={CROSS_COMPILER}"]
    run("cmake", "-S", str(source), "-B", str(build), *options)
    run("cmake", "--build", str(build), "--parallel")
    return (build / "bin/libopenjp2.so").read_bytes()


def write_jar(entries, jar):
    part = jar.with_name(jar.name + ".part")
    with zipfile.ZipFile(part, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as out:
        manifest = {"META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\r\n\r\n"}
        for name, data in {**manifest, **dict(sorted(entries.items()))}.items():
            # A fixed date, so the same inputs give the same jar.
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            out.writestr(info, data)
    part.replace(jar)


def main():
    if platform.system() != "Linux":
        raise ValueError("this runs on Linux only")
    pins = json.loads((HERE / "natives.json").read_text(encoding="utf-8"))
    check_versions(pins, ROOT)
    entries = {}
    with tempfile.TemporaryDirectory() as directory:
        scratch = Path(directory)
        for item in pins["downloads"]:
            print(f"   {item['what']} {item['version']}", flush=True)
            for name, data in collect(item, fetch(item["url"], item["sha256"]), scratch).items():
                if entries.setdefault(name, data) != data:
                    raise ValueError(f"two downloads supply {name}")
        print("   FFmpeg", flush=True)
        entries[FFMPEG_MEMBER] = ffmpeg(scratch)
        print(f"   OpenJPEG {pins['openjpeg']['version']}, compiling", flush=True)
        entries[pins["openjpeg"]["member"]] = openjpeg(pins["openjpeg"], scratch)
    for name, data in entries.items():
        if is_native(name):
            check_elf(name, data)
    write_jar(entries, JAR)
    print(f"==> {JAR.relative_to(ROOT)} ({JAR.stat().st_size / 2**20:.0f} MB, {sum(map(is_native, entries))} native files)")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, subprocess.CalledProcessError, zipfile.BadZipFile) as error:
        sys.exit(f"!! {error}")
