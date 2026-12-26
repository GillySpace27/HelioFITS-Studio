# Libraries for ARM64 Linux

`build_natives.py` puts together `lib/jhv/jhv-natives-linux-arm64.jar`, which holds every native
library HelioFITS Studio needs on an ARM64 (aarch64) Linux machine. `ant natives`, and so `ant jar`,
runs it there and only there. The jar is not in git, and no other platform's package carries it.

On Ubuntu 24.04, with Java 25:

```sh
sudo apt-get install ant git cmake gcc python3
ant jar && ./run.sh                     # from the source tree
release/package-app.sh linux-arm64      # the package, with its own Java
```

## Where each library comes from

| Library | Source | Licence notice |
|---|---|---|
| JNISpice (CSPICE N0067) | JHelioviewer's own ARM64 build. Its `jnispice.jar` at that commit is the same file as `lib/jnispice.jar` here | `SPICE.txt` |
| ANGLE (`libEGL`, `libGLESv2`) | JHelioviewer's copy, built by `bogdanni/angle-builds` for Electron 44.12.1. The other platforms here carry the build for 44.3.0 | `LinuxARM64-Notices.txt` |
| LWJGL, SQLite, FlatLaf | Maven Central, the same versions as the jars in `lib/` | the same as those jars |
| FFmpeg | BtbN, the same FFmpeg revision as the x86_64 package. Recorded in `extra/ffmpeg/ffmpeg.json` | `FFmpeg-Notices.txt` |
| OpenJPEG 2.5.4 | Compiled here from its pinned commit: the project publishes no ARM64 Linux build | `OpenJPEG.txt` |

Addresses and SHA-256 values are in `natives.json`. A download that does not match is refused, and
so is a library that is not ARM64.

## Changing one

Edit `natives.json` (FFmpeg: the `linux-arm64` entry in `extra/ffmpeg/ffmpeg.json`, then regenerate
the notice as `extra/ffmpeg/README.md` says) and run:

```sh
python3 -m unittest discover -s extra/linux-arm64
```

JHelioviewer replaced JNISpice with a library of its own on 2026-12-15, so later commits there have
no `libJNISpice.so`. The recipe it was built with is `extra/jnispice/` at the pinned commit.
