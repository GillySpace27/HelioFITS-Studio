# HelioFITS Studio

[![DOI](https://zenodo.org/badge/DOI/10.5281/zenodo.23541893.svg)](https://doi.org/10.5281/zenodo.23541893)
[![Latest release](https://img.shields.io/github/v/release/GillySpace27/HelioFITS-Studio?include_prereleases&style=flat)](https://github.com/GillySpace27/HelioFITS-Studio/releases)
[![checks](https://github.com/GillySpace27/HelioFITS-Studio/actions/workflows/checks.yml/badge.svg?branch=master)](https://github.com/GillySpace27/HelioFITS-Studio/actions/workflows/checks.yml)
[![License: MPL-2.0](https://img.shields.io/badge/License-MPL--2.0-blue.svg)](LICENSE)
[![Docs](https://app.readthedocs.org/projects/heliofits-studio/badge/?version=latest)](https://heliofits-studio.readthedocs.io/)
![Platforms: macOS, Windows, Linux](https://img.shields.io/badge/platform-macOS%20%7C%20Windows%20%7C%20Linux-lightgrey.svg)

> **The HelioFITS suite**
> - [HelioFITS Peek](https://github.com/GillySpace27/HelioFITS-Peek): solar FITS thumbnails and previews in macOS Finder and Quick Look.
> - [HelioFITS Studio](https://github.com/GillySpace27/HelioFITS-Studio): a desktop viewer for coronagraph and wide-field solar imagery, forked from JHelioviewer.
> - [HelioFITS Suite](https://github.com/GillySpace27/HelioFITS-suite): how the programs fit together, with one DOI to cite them all.

HelioFITS Studio is a desktop viewer for solar and heliospheric imagery, built around coronagraph and wide-field data such as NASA's PUNCH mission, SOHO/LASCO and PROBA-3/ASPIICS. It is a fork of [JHelioviewer](https://www.jhelioviewer.org), the open-source solar image browser of the ESA/NASA Helioviewer Project. We kept JHelioviewer's 3-D view of the Sun, its timelines and its event overlays, and added the tools we needed to work with the outer corona.

**Status: pre-release.** The 0.x releases are published so that they can be tried, and broken, ahead of 1.0. We use it every day on Apple Silicon Macs. Since 0.8.2 there are also packages for Intel Macs, Windows and Linux; our automated checks build and start each of them on every release. A few people have used it on Windows; nobody has yet tried it on a real Linux machine or an Intel Mac. Please tell us what goes wrong (see [Reporting problems](#reporting-problems)).

## Why this fork exists

We work with NASA's PUNCH mission and the wider coronagraph record, and that work needed several things JHelioviewer did not do: load PUNCH data, read calibrated LASCO FITS straight from NRL, stretch the outer corona so that it has room to read, and equalize its steep radial falloff. HelioFITS Studio is where we build those tools and share them with other researchers.

We distribute it as a separate application under its own name so that it is not mistaken for an official JHelioviewer release, and so that problems with our additions come to us rather than to the JHelioviewer team, who did not write that code. Earlier builds were published on this repository as the *JHelioviewer PUNCH & Coronal Research Distribution* (tagged v5.6a to v5.6d); HelioFITS Studio continues that line. During September 2026 it was called HFStudio and then, briefly, PUNCHStudio, before coming back to this name; the [HelioFITS Peek](https://gilly.space/heliofits/) Quick Look extension is a separate project. HFStudio remains its short technical name, which is why the downloads and the settings folder carry it.

## Relationship to JHelioviewer

JHelioviewer is developed by the ESA JHelioviewer team as part of the ESA/NASA Helioviewer Project, and was enhanced at ROB/SIDC. HelioFITS Studio is not affiliated with or endorsed by that project. We do intend to stay close to it, in both directions: we merge JHelioviewer's own development into this fork (version 0.8.0 includes it up to 28 July 2026), and we offer back what is of general use.

Several of our additions have already been taken into JHelioviewer's development line and are credited in its pending 5.10.0 changelog: the PUNCH layer and its colormap, the RHEF filter, the two wide-field projections (called RadialWarp and RectWarp there, Helioradial and Helioradial Unrolled here) and the grid colour controls. Smaller fixes have followed, and further changes are open as [pull requests](https://github.com/Helioviewer-Project/JHelioviewer-SWHV/pulls?q=is%3Apr+author%3AGillySpace27).

## What is different from JHelioviewer

- PUNCH data straight from the SDAC archive, named by product and pipeline version, with a shared display range so that a movie does not strobe from frame to frame.
- Native LASCO C2 and C3 FITS from NRL, with monthly background subtraction, the correct orientation on either side of SOHO's roll flips, and pointing recovered for frames whose headers lost it.
- The Sun-centred Helioradial projection and its unrolled form, where a single control trades linear distance for compression of the outer corona, the RHEF radial histogram equalizing filter, and filters that work across a sequence of frames.
- CME tracking against the CACTus catalog, a point cloud layer, and an experimental Observer Sky projection that looks outward from the observer rather than at the Sun.
- An HDR canvas on Macs with an EDR display, and deep-colour movie, PNG and EXR export.

The full record, including the JHelioviewer changes merged here, is in [changelog.md](changelog.md).

Every archive, catalog and file format the application can load is listed in [docs/data-sources.md](docs/data-sources.md), so you can check that your data is covered before installing.

## Continuing in Python

Layers > Send to Python writes a FITS layer's frames as science FITS and puts code on the clipboard that opens them all with [sunpy](https://sunpy.org). Layers > Array for Python puts every layer on one sky grid as a single array for matplotlib. To drive Studio itself from a script or notebook, install our Python package, [`pyheliofits`](https://pypi.org/project/pyheliofits/) (`python3 -m pip install pyheliofits`), and turn on Settings > General > Local API. The manual's page [From Studio to Python](manual/from-studio-to-python.md) covers both, and says how the exported files differ from the picture on screen.

## Installing

Every package on the [Releases page](https://github.com/GillySpace27/HelioFITS-Studio/releases) carries its own Java runtime, so there is nothing else to install. The downloads are named HFStudio, the application's short technical name.

- **Apple Silicon Mac:** open `HFStudio-<version>.dmg` and drag HelioFITS Studio to Applications. The dmg is signed and notarized.
- **Intel Mac:** the same, with `HFStudio-<version>-intel.dmg`, also signed and notarized.
- **Homebrew (Mac):** `brew tap GillySpace27/tap` once, then `brew install hfstudio` (one line: `brew install --cask GillySpace27/tap/hfstudio`), and `brew upgrade --cask hfstudio` to update (the old name `heliofits-studio` still works). If a newer Homebrew refuses the tap as untrusted, run `brew trust gillyspace27/tap` first (Studio's own updater leaves a brew install to brew). Needs macOS 14 or later.
- **Windows:** right-click `HFStudio-<version>-windows.zip`, choose *Extract All* (it will not start from inside the zip), and run `HFStudio\HFStudio.exe` from the folder it makes. There is no installer and no administrator rights are needed: the app writes only to your own folders. The zip is code-signed, but SmartScreen is slow to learn a new publisher, so Windows may still warn that it protected your PC; choose *More info*, then *Run anyway*.
- **Linux:** unpack `HFStudio-<version>-linux.tar.gz` anywhere and run `HFStudio/bin/HFStudio`. This package is for 64-bit Intel and AMD (x86_64). On an ARM64 (aarch64) machine, such as Ubuntu in a virtual machine on an Apple Silicon Mac, take `HFStudio-<version>-linux-arm64.tar.gz` instead (from 0.9.5 on); the x86_64 one stops there with "Exec format error". Both need glibc 2.34 or newer (Ubuntu 22.04, Debian 12, RHEL 9 and later): the bundled JPEG 2000 decoder does not load on older systems.

The Intel Mac and Linux packages pass our automated checks but have not yet been used on real machines, and the Windows package only by a few people, so we would especially like to hear how they go.

For anything else, the cross-platform `HFStudio-<version>.zip` runs wherever Java 25 or newer is installed (for example Temurin 25 from [adoptium.net](https://adoptium.net), or `brew install openjdk@25`): start `run.command` on macOS, `run.sh` on Linux or `run.bat` on Windows. It has no libraries for ARM64 Linux, so use the package above there. On Windows the zip's JPEG 2000 decoder also needs Microsoft's Visual C++ runtime, which most machines already have.

## Coming from JHelioviewer

The first time it runs, HelioFITS Studio copies your settings and saved states from `~/JHelioviewer-SWHV` into `~/HFStudio` and leaves the originals alone, so JHelioviewer keeps working beside it. The copy only happens while `~/HFStudio` does not exist yet. Old sessions can always be opened directly with File > Open Session...

## Licence, source code and bundled components

HelioFITS Studio is released under the Mozilla Public License 2.0, the same licence as JHelioviewer (see [LICENSE](LICENSE)). Files that came from JHelioviewer keep that licence and their notices. The complete source of every release is this repository, and each entry on the Releases page carries the source it was built from.

The downloads also bundle libraries and native programs that carry their own licences, and the About dialog credits each of them. JPEG 2000 images are decoded by OpenJPEG under the BSD 2-clause licence, rather than by the proprietary Kakadu codec that JHelioviewer uses: that is what makes this fork's binaries ours to give away.

The name JHelioviewer appears here only to say where this software comes from. It belongs to its project, and the MPL grants no rights in it.

## Citing

If HelioFITS Studio helps your research, please cite:

- **HelioFITS Studio:** Gilly, C. R., *HelioFITS Studio*, Zenodo, https://doi.org/10.5281/zenodo.23541893. That concept DOI always resolves to the newest release. Each release also has its own DOI; 0.9.4 is https://doi.org/10.5281/zenodo.24576083, 0.9.2 is https://doi.org/10.5281/zenodo.24177191 and 0.9.1 is https://doi.org/10.5281/zenodo.23942088. [CITATION.cff](CITATION.cff) has the details, and GitHub's "Cite this repository" button turns it into APA or BibTeX.
- **The HelioFITS Suite:** Studio is part of the [HelioFITS Suite](https://github.com/GillySpace27/HelioFITS-suite), https://doi.org/10.5281/zenodo.23524598.
- **The JHelioviewer paper it is built on:** Müller et al. (2017), *Astronomy & Astrophysics* 606, A10, https://doi.org/10.1051/0004-6361/201730893.
- **If you used the RHEF filter:** Gilly & Cranmer (2025), *Solar Physics* 300, 174, https://doi.org/10.1007/s11207-025-02578-x.

```bibtex
@software{gilly_heliofits_studio,
  author    = {Gilly, Chris R.},
  title     = {{HelioFITS Studio}},
  year      = {2026},
  publisher = {Zenodo},
  doi       = {10.5281/zenodo.23541893},
  url       = {https://doi.org/10.5281/zenodo.23541893}
}
```

A dedicated HelioFITS Studio methods paper is in preparation.

## Reporting problems

Please report problems on this repository's [issue tracker](https://github.com/GillySpace27/HelioFITS-Studio/issues), or write to gilly@nwra.com. The JHelioviewer team did not write the code added here, so problems with HelioFITS Studio should not go to them.

## Building from source

We build with Apache Ant and Java 25.

```bash
ant run
```

Working with an AI agent, or new here: read [`CLAUDE.md`](CLAUDE.md) first. It names the safe way to run a development build (a throwaway home, never the installed app), the checks, and what must not change.

`ant run` compiles the application, packages `HFStudio.jar` and starts it. `ant jar` stops after packaging, and `ant test` compiles and runs every self-check in `extra/test`. On macOS the build also compiles the small Metal host library in `native/macos` that the HDR canvas needs. Release packaging, signing and the field guide live in `release/`.

## Repository layout

`src` holds the application and `resources` its shaders, colour tables, settings and SPICE kernels. `lib` carries the bundled libraries and platform natives, and `native` the macOS Metal host. `extra` has build tools, test data and the self-checks, `docs` the design notes, and `release` the packaging and release tooling. `archive` keeps files that no longer belong to the application but are worth having on record; `archive/README.md` explains what is there.
