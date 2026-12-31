# Releasing HelioFITS Studio

Authoritative procedure for shipping a HelioFITS Studio release. If this file
and `skills/ship-hfstudio/SKILL.md` ever disagree, **this file wins** and the
skill gets fixed.

Gilly can follow this by hand with no assistant present. That is the point.

## One command: `release/release.sh <version>`

Gilly types the tag once in Terminal.app, or gives his yes in writing ("I confirm, deploy Studio v0.9.1") and
an agent passes it as `--confirm v<version>` (the deploy-studio skill), which must equal the tag, implies
`--auto-smoke`, and makes the run ask nothing more, so it can go unattended. It does preflight (proxy, notary profile, Intel JDK,
parity Python, Friday rule), clones origin/master fresh on branch `master`, builds Intel then Apple Silicon
(so the jar is final), notarizes, runs parity on the frozen jar (hash checked before and after), runs
`ship.sh gate`, publishes, waits for `package.yml`, opens and merges the site PR from its own clone of the
site repo (never `~/vscode/Website`), and verifies the live feed, asset hashes, stapling and Gatekeeper.
`--resume` continues after a failure, `--auto-smoke` accepts `smoke_dmg.sh` as the smoke test, `--check`
is the read-only preflight. Without `--confirm` it refuses an agent session or a missing terminal, since the
typed tag is then the approval. Either way the yes covers that tag only, and the per-step gates below stay in
force underneath it: release.sh hands them the approval itself, and nobody sets `HFS_*_APPROVED` from outside.

## What ships, and from where

One repository, **`GillySpace27/HelioFITS-Studio`**:

| | Path | Holds |
|---|---|---|
| **Source** | the repository root (`PUNCH_Science/JHelioviewer-SWHV`), branch `master` | The application. Every shipped feature. |
| **Tooling** | `release/` in the same repository | `deploy_release.sh`, the guide generator, the icon, the tracker. No application code. |

The repository slug is set once, as `REPO` near the top of `deploy_release.sh`;
the tracker and the guide generator read it from there. The app itself carries
the same slug in the update-check, download and issue-tracker URLs in
`src/org/helioviewer/jhv/app/AppInfo.java`, so a rename touches both.

The version is the **`VERSION`** file at the repository root. It sets the tag
(`v<version>`) and the asset names. `jpackage` needs a purely numeric version,
so `VERSION` must look like `0.8.0`; `deploy_release.sh` refuses anything else.

**Every release gets its own tag and its own release object.** Assets are never
replaced in place. The previous release keeps its binaries, so a collaborator
whose workflow breaks on a new build can go back to the one that worked. The tag
is cut at the commit the build actually came from, which is also the only
reliable way to answer "what source is in this binary?".

Tags follow `VERSION`: `v0.8.0`, then whatever the next bump is. Versions below 1.0 publish as GitHub pre-releases, and 1.0 and later as normal releases. `publish`
**refuses** to touch a tag that already has a release, so shipping again means
bumping `VERSION` first. A release is never deleted. To correct a mistake on the
newest release, withdraw it instead: ask Gilly; with his yes for that release, add
a first line to its notes saying it is superseded and by which version
(`gh release edit <tag> --notes-file <file>`), fix the problem, bump `VERSION`,
and ship the fix through this procedure as a new release.

Public link: **<https://gilly.space/heliofits-studio>**, a download page that asks GitHub
for the newest release each time it loads, so it cannot go stale when a new
release is cut. Older builds stay on the repository's `/releases` page, which is
the way back to a previous one. GitHub Pages is case-sensitive, so `/jhv` and `/JHV` are separate paths;
both exist and both were fixed. Only ever hand out the lowercase form.

Nine assets, six from `publish` on the Mac and three added by CI. A tenth, `HFStudio-<version>-parity.json` (step 5b), was appended later and is also attached by `publish`. Their names are
listed once, in **`release/assets.txt`** (`<pattern> local|ci`, `{v}` for the
version); `publish`, the tracker and `package.yml` read that file, and rows are
only ever appended:

- `HFStudio-<version>-intel.dmg`: the same for Intel Macs, built on the Apple
  Silicon Mac from an Intel JDK under Rosetta (step 4). Tested under Rosetta,
  not yet on an Intel Mac. CI (`package.yml`, job `macos-intel`) builds the
  same bundle unsigned and starts it on GitHub's Intel Mac runner, but that
  runner's virtual GPU lacks Metal's mac2 family, so ANGLE cannot draw there:
  CI shows it starts as Intel code, reaches its window and decodes with the
  bundled OpenJPEG, and nothing about graphics. Optional: `publish` attaches it only if it exists,
  and the release notes point Intel users at the zip otherwise.
- `HFStudio-<version>.dmg`: signed, notarized, stapled macOS app with an
  embedded JRE. **Apple Silicon only.** Double-click, no Java, no Gatekeeper
  prompt. This is what almost everyone should get.
- `HFStudio-<version>.zip`: cross-platform, needs the user to install Java 25.
  The Intel Mac route; its Linux and Windows launchers are checked in CI
  (`launch.yml`) but have not been used on real hardware.
- `HFStudio-<version>-windows.zip` and `HFStudio-<version>-linux.tar.gz`:
  self-contained app-images with embedded Java, built by
  `release/package-app.sh` in CI (`.github/workflows/package.yml`) and
  **attached by CI about ten minutes after `publish`**, only if each package
  started, drew an image and decoded a JPEG 2000 file with its own bundled
  OpenJPEG. x86-64 only. The Windows files are code-signed in CI (Azure
  Artifact Signing, publisher is Gilly's legal name) before zipping. A new
  certificate has no SmartScreen reputation yet, so early downloads may still
  warn on first run (More info, Run anyway; no admin needed: it is an
  app-image, not an installer). CI draws in software. A few people have run
  the Windows package; nobody has used the Linux one on real hardware yet.
- `HFStudio-<version>-linux-arm64.tar.gz`: the same for ARM64 (aarch64) Linux, from
  0.9.5 on, built and started by `.github/workflows/linux-arm64.yml` (which
  `package.yml` calls) on GitHub's ARM machine. Its libraries are put together
  during the build from pinned downloads (`extra/linux-arm64/README.md`). The
  attach job waits for it too: if it fails, no CI package is attached.
- `HFStudio-Guide.pdf` / `.md`: the field guide, generated from
  `guide_content.json` + `guide_assets/`.
- `fabric_suvi.json.gz`: demo point cloud, opened from the Point Cloud layer.

**macOS arm64 is the platform used daily; Windows has a few users; Linux is untested.**
Say so when sharing. Gilly wants the Windows and Linux tiles offered anyway
(2026-10-08): a report of how it broke beats a visitor who never tries. A tile
is turned on by its `confirmed` flag in
`heliofits-studio/index.html` (the `GillySpace27.github.io` repository), and the release
also carries that platform's file.

## Homebrew tap

The Mac cask lives in its own repository, **`GillySpace27/homebrew-tap`** (`Casks/hfstudio.rb`; the tap's `cask_renames.json` keeps the old token `heliofits-studio` working);
the template and the bump script are `release/homebrew/` here. Rules:

- **Every release updates the tap.** `release.sh` has a `tap` step after the site PR: it bumps `version` and
  both dmg checksums from the release notes (`bump_cask.py`), pushes to the tap's `main`, and checks the raw
  file serves the new version. Gilly's one release yes covers that push.
- **`HFS_TAP_DIR`** names a local clone of the tap to use. Unset (the normal case) means a fresh clone in
  `~/hfs-release/tap-<version>`. The value `skip` is the only way to leave the step out; the run says so and
  the tap must then be bumped by hand. Any other failure stops the run, so the tap cannot go stale quietly.
- **Never `brew uninstall --zap` to test it**: the cask's `zap` trashes `~/HFStudio`. Test with
  `brew install --cask --appdir=<temp dir> GillySpace27/tap/hfstudio`, then plain `brew uninstall`.
  A leftover `Caskroom/hfstudio` (or old `Caskroom/heliofits-studio`) folder makes the in-app updater defer to brew on that machine.
- **Why a tap:** Homebrew's main cask repository wants notable software, so a bare `brew install hfstudio` is not
  possible; users run `brew tap GillySpace27/tap` once. Newer Homebrew may ask them to `brew trust gillyspace27/tap`.
  The tap's README holds the user text and the Peek cask's bump steps; keep it in step with the README here.
- The cask needs macOS 14 (`depends_on`, and `LSMinimumSystemVersion` in the bundle): the bundled Python
  extensions are built for it. Livecheck reads the releases Atom feed because every release is a pre-release.
- Changing the cask's layout (the `on_arm`/`on_intel` blocks, the `version` line) means changing
  `bump_cask.py` with it; it refuses a cask it no longer understands.

## Legacy names

A few identifiers still carry the preview's JHelioviewer naming. Each one points
at something outside `release/`, so renaming it is a deliberate change with a
second half, not a string edit.

- **`jhv-notary`**, the `notarytool` keychain profile (the `NOTARY_PROFILE`
  default in `deploy_release.sh`). It is a credential in Gilly's login keychain.
  Store the credential under the new name first (the command is in the
  2026-08-23 credentials entry below), then change the default. Changing only
  the script breaks `notarize`.
- **`gilly.space/heliofits-studio`**, the download page handed to collaborators, with
  every earlier address forwarding to it: `/punchstudio` and `/PUNCHStudio`, `/hfs`,
  `/hfstudio`, `/HFStudio` and `/HFS`, and the oldest `/jhv` and `/JHV`. It
  lives in the site repository (`GillySpace27.github.io`), outside this one. It
  asks GitHub for the newest release when it loads, so a release needs no edit
  there; its fixed fallback links (used only when GitHub cannot be reached)
  name v0.8.6 (read 2026-10-13 in `heliofits-studio/index.html` on the site's
  master; the site's `tools/pin_studio_fallback.py` moves them to a new release). The tracker's `live` check reads it. The old links have been
  sent to people, so keep them all working.
- **`GillySpace27/HelioFITS-Studio`**, the repository slug. It began as
  `HelioFITS-Studio`, became `HFStudio` on 2026-09-18 and `PUNCHStudio` on
  2026-09-21, and returned to `HelioFITS-Studio` on 2026-09-23. GitHub forwards
  the web, git, API and raw addresses of every earlier name, and the update
  check in 0.8.0 through 0.8.2 depends on that. Never create a repository
  under `HFStudio` or `PUNCHStudio`: doing so ends the forwarding for that
  name. The application's technical name is `HFStudio` again (the jar, the
  class, the settings folder, the bundle id, the asset names), as it was in
  0.8.0 to 0.8.2; people read "HelioFITS Studio".
- **`org.helioviewer.jhv`, `libjhvmetalhost.dylib`, the `jhv/macos-arm64`
  resource path**: application identifiers that `deploy_release.sh` has to
  match (`--main-class`, `DYLIB`, `ARCH_RES`). They change with the app code or
  not at all.

Two open decisions for Gilly, recorded here; no step has acted on either:

- **The tracked `lib/natives-macos/libjhvmetalhost.dylib`.** `ant build-metal-host`
  produces it and `ant clean` deletes it, yet it is tracked, so a clean build
  can leave the tree dirty, and a rebuilt copy must never be committed. Options:
  (a) keep it tracked and keep not committing rebuilt copies (today); (b) stop
  tracking it, Gilly's own commit, with `.gitignore` covering it, after which a
  fresh clone needs `ant jar` on macOS before the first run (history keeps every
  old copy either way).
- **Stale local binaries** (git-ignored, outside any commit): older
  `release/HFStudio-0.8.0.*` and `0.8.1.*` dmgs and zips (about 1 GB, 2026-09-28
  map) and a root `PUNCHStudio.jar`. Options: (a) leave them; (b) Gilly moves
  them to an archive folder outside the repository. `extra/tools/worktree_report.sh
  --release-dir` lists them with sizes; it never moves them.

## The modes

```
./deploy_release.sh package     # regenerate guide + repackage zip, locally. No network.
./deploy_release.sh guide       # re-upload ONLY the guide PDF+MD. Fast iterate.
./deploy_release.sh publish     # repackage + tag + create the public release. OUTWARD; needs the typed tag or HFS_PUBLISH_APPROVED.
./deploy_release.sh notarize    # clean rebuild -> signed + notarized + stapled .dmg
./deploy_release.sh notarize-resume  # finish a pending submission: poll, staple, receipt
./deploy_release.sh notes       # print the release notes publish would post. No network.
```

The asymmetry that bites people:

- **`notarize` does a clean rebuild of its own** (`ant clean jar
  build-metal-host` at the repository root), so its `.dmg` is always built from
  the current working tree.
- **`package` and `publish` do NOT build anything.** They repackage whatever
  `HFStudio.jar` is sitting at the repository root, and `publish` uploads
  whatever `.dmg` already exists in `release/`. A stale jar or a stale dmg ships
  silently.

Hence the ordering rule below.

## The phases (`release/ship.sh`)

`release/ship.sh` runs the procedure below in five phases. Each stops at the
first tracker row that is not PASS and prints that row's next step. The steps
stay the procedure; the phases only run them in order.

| Phase | What it runs | Steps |
|---|---|---|
| `release/ship.sh bump <version>` | writes `VERSION` with no trailing newline; refuses without a `## ... <version> ...` heading in `changelog.md` | before 1 |
| `release/ship.sh prepare` | tracker row `pushed`; the tag typed at a terminal, or `HFS_NOTARIZE_APPROVED=<tag>` for that one run (the build goes to Apple); `ant clean check-all`; `notarize`, and `MAC_ARCH=x64 notarize` when `release/.jdk-x64` exists; `package`; tracker rows `pushed` to `zip` | 1 (checked, not pushed), 2, 3, 4 |
| `release/ship.sh gate` | `publish --dry-run`; `build_guide.py --strict`; `release/smoke_dmg.sh` on each dmg (starts it from an empty directory with a throwaway home, Intel under Rosetta, and fails on no drawing, an uncaught exception or a missing class); the smoke test, typed as `smoke-tested` or, with no terminal, `HFS_SMOKE_APPROVED=<tag>` after Gilly's yes; prints the gate text for Gilly | 5, 6 (the question) |
| `release/ship.sh publish` | the tag typed at a terminal, or `HFS_PUBLISH_APPROVED=<tag>` for that one run; then `deploy_release.sh publish` | 6 (after his yes) |
| `release/ship.sh confirm` | waits up to 30 minutes for `package.yml` on the tag; tracker rows `published`, `live`, `ci_package`, `assets_all` | 7 |

`smoke_dmg.sh` starts the app from an empty directory on purpose: the app looks for
`lib/natives-macos/libjhvmetalhost.dylib` relative to the working directory before its own
copy (`AngleLibraries.libraryPath`), so starting a dmg's app from inside a checkout tests that
checkout's dylib. Finder starts apps in `/`.

Nothing in `ship.sh` pushes a branch. `HFS_PUBLISH_APPROVED` is set only after
Gilly's yes in chat, only to that exact tag, and only for that one invocation.
`HFS_NOTARIZE_APPROVED` is the same kind of yes for `prepare`, which uploads the build to
Apple; it is a separate question, so one variable never answers the other. Running
`deploy_release.sh notarize` by hand is not gated.

## Procedure

### 1. Land and push the source

The jar is built from the **working tree**, not from `HEAD`. Uncommitted source
in `src` or `resources` therefore ends up inside the shipped binary while the
recorded revision points at a commit that does not contain it, which makes
"what is actually in this build?" unanswerable later. The same goes for a
`VERSION` bump: commit it with the source, or the tag and the file in the tagged
commit disagree.

```sh
cd ~/Documents/NWRA/PUNCH_Science/JHelioviewer-SWHV
git branch --show-current                 # must be master
git status --short src resources VERSION  # must be empty
git push origin master
```

### 2. Build the jar, with the dylib

```sh
cd ~/Documents/NWRA/PUNCH_Science/JHelioviewer-SWHV
ant clean jar build-metal-host
```

`build-metal-host` compiles `native/macos/jhv_metal_host.m` into
`lib/natives-macos/libjhvmetalhost.dylib`, and `ant clean` deletes it. A jar
built without it launches and then dies with `NoClassDefFoundError:
MacAngleBridge` (2026-08-18, below). In this repository's `build.xml`, `jar`
depends on `build-metal-host`, so `ant clean jar` produces the dylib as well;
naming the target explicitly costs nothing.

Then run the gate (it compiles again; nothing is packaged):

```sh
ant check-all
```

Every step prints one line, `check-all: <step>: ok|FAIL|SKIPPED: <reason>`, and the last line
must read `check-all: N ok, 0 failed, S skipped`. Read every SKIPPED line: it names what could
not run here (glslangValidator, ruff, a check that printed SKIP). Install what is missing and
rerun rather than ship past it. `ant test` alone is not the gate: it runs only the `*Check`
classes.

Confirm the jar records the commit you just pushed:

```sh
unzip -p HFStudio.jar META-INF/MANIFEST.MF | grep -i revision
git rev-list --count HEAD          # must match
```

That `revision` is `git rev-list --count HEAD` evaluated at build time. It is
the only provenance link between a shipped binary and its source, so it is
worth one command to check.

### 3. Regenerate the guide

```sh
cd ~/Documents/NWRA/PUNCH_Science/JHelioviewer-SWHV/release
python3 build_guide.py
```

Screenshots in `guide_assets/` are captured by hand from a running build. If a
feature changed how something looks, recapture before regenerating, or the
guide documents a version that no longer exists. A figure named in
`guide_content.json` with no file in `guide_assets/` is skipped with a
warning; `python3 build_guide.py --strict`, which `publish` and `ship.sh gate` run, stops
instead and names them. Six were missing when the check was added (`fig_punch_dialog`,
`fig_aspiics`, `fig_rhef`, `fig_grid`, `fig_trackcme`, `fig_pointcloud`). Three can be drawn
from tracked state files: `release/capture_guide_shots.sh` (Linux under `xvfb-run`, or the
`guide` workflow, started by hand) opens a copy of each of
`release/guide_states/fig_grid.jhv`, `fig_rhef.jhv` and `fig_pointcloud.jhv` and leaves the
screenshots for review; a picture goes into `guide_assets/` only after Gilly has looked at
it. On a Mac it photographs the whole screen, so it refuses unless `HFS_CAPTURE_ON_MAC=1`.
`fig_trackcme` needs the CACTus and LASCO servers, and `fig_aspiics` and
`fig_punch_dialog` are captured by hand. Capturing or dropping each is Gilly's call.

`build_guide.py` supports `**bold**` and `` `mono` `` only. `*italic*` renders
literally. `@VERSION@` and `@REPO@` in `guide_content.json` are replaced with
the `VERSION` file and `REPO` from `deploy_release.sh`, so the guide never names
a stale version or repository.

#### Docs pointers in the changelog (DOCS-1)

Every top-level bullet in the version's `changelog.md` section ends with a pointer that says where
the change is documented, so the changelog and the docs cannot drift apart unnoticed:

```markdown
- Templates open a saved scene on a relative date range. [docs: release/guide_content.json]
- A race in the decode pool no longer drops a frame. [docs: none]
```

A pointer names one or more repository paths, comma separated (an `#anchor` is allowed), or
`none`. `python3 release/docs_check.py` checks the section for `VERSION`: a bullet with no pointer,
a path that does not exist, or a path unchanged since the previous `v*` tag is reported.
`ant check-all` (step `docs`) and `ship.sh gate` run it in warn-only mode for now; `--strict`
makes it fail, and turning that on is Gilly's call. The pointers never reach people:
`AppInfo.whatsNew` (the Welcome window), the release notes and the feed record strip them.
A pointer at the user manual names its page, for example `[docs: manual/loading-data.md]`.

#### The user manual (DOCS-2)

`manual/` is the user manual: Sphinx with MyST Markdown, HTML and PDF, built by Read the Docs from
`.readthedocs.yaml`. How it is built and what is generated is in `manual/README.md`. `ant check-all`
(steps `manual-refs` and `manual`) and `ship.sh gate` fail when its generated pages are stale, when it
names a menu item that does not exist, or when Sphinx warns. Until Gilly switches the release asset
over, the field guide above (`HFStudio-Guide.pdf`) is still what a release attaches.

### 4. Notarize (builds the dmg)

```sh
cd ~/Documents/NWRA/PUNCH_Science/JHelioviewer-SWHV/release
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-25.jdk/Contents/Home \
  ./deploy_release.sh notarize
```

Takes several minutes and talks to Apple twice (timestamping, then the notary
service). Both are network steps that fail transiently; see the incident log.

The app carries HelioFITS Core (the FITS library engine behind Use FITS and Studio's
ingest) at `Contents/Resources/heliofits-core`: `notarize` clones the core's repository
(`GillySpace27/pyHelioFITS`, once `GillySpace27/heliad`) at the commit `release/fits-core.txt` pins,
builds a Python with that commit's `tools/bundle_python.sh` (`app/tools/` up to 597841c; python-build-standalone,
checksum-checked, from GitHub), works out whether the core runs as `pyheliofits.core` (pyHelioFITS
#44 and later) or `heliofits_core` (before it), writes that to `HFCORE_MODULE` in the bundle for
Studio to read, and refuses a core that has neither with `layer-upgrade`. The repository is
private, so the clone needs GitHub access; `HFCORE_REPO=<local clone>` (or `HELIAD_REPO`, its
old name) uses a checkout that has the commit instead. To give a release a
newer core, change the pin on a branch and say what it brings in the notes.

Before the dmg is built, `notarize` checks the ffmpeg and licence manifests
(`--check`, offline), signs with the tracked `release/entitlements.plist`, and runs
`release/verify_signatures.sh` on the app: every Mach-O in the bundle and inside its
jars must carry team `UB45PPC2JS` and the hardened runtime. Then it submits without
`--wait`, believes the upload only when notarytool says `Successfully uploaded file`,
records the submission in `release/.notarize-pending.json` (`-intel.json` for
`MAC_ARCH=x64`), and polls `notarytool info` every 30 s for up to 600 s. `Accepted`
goes on to staple; `Invalid` or `Rejected` saves Apple's log as
`release/.notarize-log-<id>.json` and fails; "does not exist" is polled once more, then
fails. If it stops with a submission pending (a locked screen, a slow queue), do not
rebuild; with the same `JAVA_HOME` and `MAC_ARCH`:

```sh
./deploy_release.sh notarize-resume
```

It refuses if the dmg is not the file that was submitted. `HFS_NOTARY_WAIT=1` brings
back the old `submit --wait` for one release. The JSON field names it reads (`id`,
`message`, `status`) had not been seen in a real run when this was written: after the
first one, compare `release/.notarize-submit.json` and `release/.notarize-info.json`
with `deploy_release.sh` and note the result in the incident log below.

Verify before going further:

```sh
xcrun stapler validate "HFStudio-$(cat ../VERSION).dmg"
spctl -a -t open --context context:primary-signature -v "HFStudio-$(cat ../VERSION).dmg"
# want: accepted / source=Notarized Developer ID
```

Then the Intel dmg, the same way with `MAC_ARCH=x64`. It needs an Intel
JDK 25 unpacked at `release/.jdk-x64` (git-ignored): jlink and jpackage have to
be the target architecture's, and they run fine under Rosetta. The Metal host
dylib is already built for both architectures. Once per JDK update:

```sh
cd ~/Documents/NWRA/PUNCH_Science/JHelioviewer-SWHV/release
API="https://api.adoptium.net/v3/assets/latest/25/hotspot?architecture=x64&image_type=jdk&os=mac"
URL=$(curl -s "$API" | python3 -c "import json,sys; print(json.load(sys.stdin)[0]['binary']['package']['link'])")
SUM=$(curl -s "$API" | python3 -c "import json,sys; print(json.load(sys.stdin)[0]['binary']['package']['checksum'])")
curl -L -o jdk-x64.tar.gz "$URL"
[ "$(shasum -a 256 jdk-x64.tar.gz | cut -d' ' -f1)" = "$SUM" ] && echo checksum OK
rm -rf .jdk-x64 && mkdir .jdk-x64 && tar -xzf jdk-x64.tar.gz -C .jdk-x64 --strip-components 1 && rm jdk-x64.tar.gz
```

```sh
MAC_ARCH=x64 ./deploy_release.sh notarize      # writes HFStudio-<version>-intel.dmg
spctl -a -t open --context context:primary-signature -v "HFStudio-$(cat ../VERSION)-intel.dmg"
```

Its receipt is `.notarize-run-intel.json`, beside the Apple Silicon one.

### 5. Smoke-test the actual artifact

Mount the dmg and launch the app it contains, not the jar you built. This is
the step that catches a bundle that is signed correctly and still broken.

Run it from the mounted image. The bundle is named `HelioFITS Studio.app`, so on the
development Mac it sits beside the dev launcher `HelioFITS Studio (dev).app` in
`~/Applications` (made by `extra/make-dev-launcher.sh`) instead of replacing it.

Quit any running HelioFITS Studio first. A second instance cannot take the JPIP
ehcache persistence lock, and the failure is not contained: `levelCache` stays
null and every image read throws, which presents as a rendering bug rather than
an "already running" message.

### 5c. Replay gate

`release/replay.sh` runs the golden set of HelioFITS Core (pyHelioFITS `tests/golden/`, four records with
their pictures) with the Core commit pinned in `release/fits-core.txt`, read out of a pyHelioFITS checkout
with `git archive` (the checkout is not switched). It needs pytest and numpy in `HELIAD_PYTHON`, runs
offline, and `release/release.sh` runs it as the `replay` step after parity. It proves the digest, the PNG
reader and the verdict logic of the bundled Core; it does not start Studio unless `HFS_REPLAY_RECORDS`
names real records, which needs a display.

```sh
HELIAD_DIR=~/heliad HELIAD_PYTHON=~/heliad/.venv/bin/python release/replay.sh
```

### 5b. Decode-parity report

`publish` refuses without `release/HFStudio-<version>-parity.json`, the record that this release's
decoder equals sunpy's on a fixed set of real files (plus the named corrections in heliad's
`docs/decode-parity.md`). It is the thing to cite in the paper for "this release". It needs the Mac that
holds `~/HeliadLibrary`, a heliad checkout with its `[parity]` extras installed, and the network (the
LASCO frames are also decoded with the NRL background subtracted):

```sh
cd ~/Documents/NWRA/PUNCH_Science/JHelioviewer-SWHV
HELIAD_DIR=~/heliad HELIAD_PYTHON=~/heliad/.venv/bin/python release/parity.sh
```

It runs `DecodeParityDump` from inside the `HFStudio.jar` at the repository root, so build the jar
(step 2) from a clean tree at HEAD first. The fixtures are pinned by SHA-256 in
`release/parity-manifest.json`, which also lists what the library could not supply. The report records the
Studio commit and jar hash, the heliad commit, the sunpy and astropy versions, every check with its value,
tolerance and basis, and the observed maxima beside the assumed tolerances. Exit 0 means every pinned run
passed; the report is written either way. `publish` then verifies that it names this jar, this commit,
this manifest and a clean heliad, and `publish --dry-run` shows its hash. Rebuild the jar and the report
is stale: run it again. Never edit the report by hand or the manifest to get a pass; a failing fixture is
a finding (see heliad's docs). The report is attached as a new asset; the name is in `assets.txt`.

### 6. Publish (GATE)

**Stop. Ask Gilly, in chat, every time.** This makes a public artifact live at
a link that has been sent to colleagues (Sarah Gibson, Ian Hewins, Yara De Leo,
Curt de Koning). A yes for one release never carries to the next.

Get the words from the script, not from memory:

```sh
cd ~/Documents/NWRA/PUNCH_Science/JHelioviewer-SWHV/release
./deploy_release.sh publish --dry-run
```

It makes every check `publish` makes and tags, pushes and uploads nothing. On
success (exit 0) it prints the gate text:

```
GATE: publish v0.8.4 at <12-hex commit> from master; way back: v0.8.3
  <sha256>  HFStudio-0.8.4.dmg
  (not built; optional)  HFStudio-0.8.4-intel.dmg
  (rebuilt by publish)  HFStudio-0.8.4.zip
  (attached by package.yml)  HFStudio-0.8.4-windows.zip
  ...
guide will be regenerated
```

Paste that output to Gilly verbatim as the question. Each `!!` line is a
refusal (exit 2) naming the step to rerun: a dmg with no receipt, or whose
sha256 or `build_sha` is not the receipt's and HEAD's (rerun step 4); `spctl`
rejecting a dmg (step 4); no Intel dmg while `release/.jdk-x64` exists (step 4,
`MAC_ARCH=x64`); not on `master`, uncommitted `src`, `resources` or
`VERSION`, or HEAD not equal to `origin/master` (step 1); a jar whose manifest
revision is not HEAD's count (step 2); the tag already at another commit or the
release already existing (bump `VERSION`); Friday after 12:00 (step 6: another
day, or `HFS_ALLOW_FRIDAY=1` for one run with Gilly's yes). Fix what it names
and run the dry run again.

After Gilly's yes for this tag, and only then:

```sh
cd ~/Documents/NWRA/PUNCH_Science/JHelioviewer-SWHV
release/ship.sh publish
```

This runs the same checks, tags the current commit as `v<version>`, pushes the
tag, and creates a **new** release with exactly the `local` rows of
`assets.txt` (the Intel dmg only if it was built). It will refuse outright if
that tag already has a release. If the tag already exists at this commit (a
publish that stopped after tagging), it is reused, never moved. There is no tag
override: the tag comes from `VERSION` alone.

`release/ship.sh publish` runs this step: at a terminal it asks for the tag; with
none it needs `HFS_PUBLISH_APPROVED=<tag>` set for that one invocation, after Gilly's
yes, and refuses (exit 2) otherwise. `deploy_release.sh publish` asks too (after its
checks, before it builds or tags anything), so calling it directly cannot publish
without the typed tag or `HFS_PUBLISH_APPROVED=<tag>`; `ship.sh` hands its answer down
so a human types the tag once. `publish --dry-run` stays read-only and asks nothing.
Before anything is tagged, `publish` also refuses release notes or a guide containing
an em dash (U+2014).

`./deploy_release.sh guide` is the one exception to "files on a release are never
replaced": it re-uploads `HFStudio-Guide.pdf` and `.md` with `--clobber`, nothing else.
It is gated like `publish`, per release, with its own variable: the tag typed at a
terminal, or `HFS_GUIDE_APPROVED=<tag>` for one run after Gilly's yes (not
`HFS_PUBLISH_APPROVED`, which is for `publish` only). Before it uploads anything it
builds the guide with `build_guide.py --strict` and scans the notes and the guide for
an em dash, so a guide with a missing figure or an em dash never replaces the published
one. Do not extend it to any other file.

The short link needs no update: the download page finds the newest release by
itself.

Publishing fires GitHub's `release: published` event, which runs
`package.yml` on the new tag. Its `attach` job uploads the Windows and Linux
packages and appends their checksums to the release notes, never replacing a
file already there. It needs nothing from you, but step 7 has to wait for it.
If a platform's checks fail, that package is simply absent from the release;
the run's evidence artifacts (screenshot, log) say why.

### 7. Confirm what actually landed

Wait for CI first:

```sh
gh run list --repo GillySpace27/HelioFITS-Studio --workflow package.yml --event release --limit 1
```

```sh
gh release view "v$(cat ../VERSION)" --repo GillySpace27/HelioFITS-Studio \
  --json assets --jq '.assets[] | "\(.name)  \(.size)  \(.updatedAt)"'
```

Every asset's `updatedAt` should be from this run. An asset with an older date
was not replaced, which is the exact failure logged for 2026-07-14 below. Nine
assets once CI has finished (eight if no Intel dmg was built); three fewer means
the Windows and both Linux packages are missing, and the `package` run for the tag
says why.

`release/ship.sh confirm` does this wait (30 minutes at most) and then runs the tracker,
whose `ci_package` and `assets_all` rows grade the CI run and every name in
`release/assets.txt`, and whose `page_fallback` row says whether the download page's
fixed fallback links name this release. `python3 skills/ship-hfstudio/scripts/status.py
--selftest` grades every check against a tag that never existed and a retired one, and
exits 1 if any check passes there.

### 8. Feed record

`publish` ends by appending this release to the HelioSoftware feed in the Website checkout (`$SITE`,
default `~/vscode/Website`): `heliosoftware/feed/heliofits-studio.json`, then `feed.xml` and
`whats-new/index.html` are regenerated. It records the Apple Silicon dmg, the Intel dmg when one was
built, the cross-platform zip and the guide, each with its sha256 and size. Which platforms are marked
confirmed follows the `confirmed` flags in `PLATFORMS` on the Website's `heliofits-studio/index.html`
(`mac` is `macos-arm64`, `intel` is `macos-x64`; Gilly's default B4, 2026-10-12), so a tile is
confirmed in one place only: flip it on the page, by hand, after Gilly has run that build on real
hardware. The guide is always confirmed and the zip never is; if the page cannot be read, only the
guide is. The Windows and Linux packages are attached by CI after publish, so they are not in the
record (records are append-only).

The step never blocks or undoes the release. If it printed `feed record NOT written`, fix the cause
and run `./deploy_release.sh feed`. The Website change is left uncommitted in the Website checkout:
committing and pushing the Website is a separate yes from Gilly. Test: `SITE=<Website checkout>
python3 extra/test/test_feed_record.py` (skipped without a Website checkout).

## Hand-off boundary

This procedure ends at "the assets on the release are the ones just built".
It does **not** cover:

- **Telling anyone.** The release going live sends no notification. Emailing
  collaborators is a separate, human step.
- **Upstream contribution.** Shipping a release is unrelated to the PRs against
  `Helioviewer-Project/JHelioviewer-SWHV`, which are gated on bogdanni.
- **Non-macOS platforms.** A few collaborators have run the Windows package
  (0.8.3 at least, per Gilly 2026-10-08); Linux has not been used on real
  hardware. Gilly wants both offered anyway, so failures get reported.

## Things that have actually gone wrong here

Append, with a date, whenever something bites. Never delete an entry.

Entries dated before 2026-09-15 describe the preview layout and are kept as
written: the source in a `jhv-demo` worktree on the `demo-all` branch, the
tooling in a separate `preview-deploy` repository
(`GillySpace27/jhelioviewer-preview-builder`, private), assets named
`JHelioviewer-PUNCH-preview.dmg` / `.zip` and `JHV-Preview-Guide.pdf`, and
hand-picked pre-release tags. The public preview was first tagged
`v5.6.0-punch-preview`, then retagged to `v5.6a-coronal-research` on the same
release object; the next preview would have been `v5.6b-coronal-research`.

- **2026-07-14: `publish` silently shipped a month-old dmg.** After the tooling
  moved into `preview-deploy/`, `$DMG` pointed at a path with no local dmg, so
  `publish` uploaded the zip and guide and left the *previous* dmg sitting on
  the release. Nothing failed and nothing warned. **Always run `notarize`
  before `publish`**, and check asset dates afterwards (step 7).

- **2026-07-22: `notarize` died with `NoSuchFileException .../runtime/Contents/Home/lib`.**
  `JAVA_HOME` was `/opt/homebrew/opt/openjdk@25`, a Homebrew prefix with no
  `lib/modules`, which is not a valid `jpackage --runtime-image` root. `ant`
  does not care; `jpackage` does. Use the Temurin path in step 4.

- **2026-07-22: Apple's timestamp server throttled a signing burst.**
  `codesign --timestamp` failed with "A timestamp was expected but was not
  found". Not a code problem. The retry in the script was widened to 12 x 30s
  to outlast it.

- **2026-07-22: `xcrun stapler staple` hung on CloudKit.** macOS has no
  `timeout`, so the script guards it with a perl `alarm`. If it hangs anyway,
  it is Apple's side.

- **2026-07-22: an interrupted notarize looked like a failure but had succeeded.**
  A submission that reaches `status: Accepted` is done server-side even if the
  local `--wait` or staple is interrupted. Query
  `xcrun notarytool info <id> --keychain-profile jhv-notary`, then staple the
  dmg you already have. Do not rebuild.

- **2026-08-18: `ant jar` alone produced a jar that dies at runtime.** Missing
  `libjhvmetalhost.dylib`, deleted by a prior `ant clean`. At the time `jar`
  did not depend on `build-metal-host`, and only `ant run` pulled it in; `ant
  run` cannot forward command-line arguments, so it cannot load a state file.
  See step 2.

- **2026-08-20: the release appeared to have vanished.** `gh release view
  v5.6.0-punch-preview` returned "not found" because the release had been
  retagged to `v5.6a-coronal-research`. Compounded by a transient NWRA
  webfilter failure at the same moment, which made it look like a network
  problem. Use the current tag.

- **2026-08-22: a session save taken mid-load could erase a layer, and the
  session restore had never run at all.** Not a release bug, but it is why the
  build being shipped now differs from the one on the release. Noted because
  "the dmg on the release is a month older than the source" was true for weeks
  without anything surfacing it. That gap is what the tracker exists to show.

- **2026-08-24: the immutability fix had the same heredoc-swallowing bug
  twice more, and one new bash-syntax trap.** `_asset_current`'s heredoc
  terminator lost its trailing newline to `.strip()` when three of it were
  joined into `_PUBLISHED`, so `EOF)` landed on one line again -- the exact
  class of bug logged the same night for `_DMG_NOTARIZED`, just in a second
  place `.strip()` reached. Separately, the `live` check wrapped `_PUBLISHED`
  (which already opens with `(`) in another `f"({_PUBLISHED})"`, producing a
  leading `((` -- bash reads that as `((...))` arithmetic evaluation, not two
  nested subshells, and fails with a syntax error before any real check runs.
  Both looked identical to a missing/stale asset: an unconditional red X in
  0.0s. Caught by running each composed check standalone with `bash script.sh;
  echo $?` instead of trusting the tracker's own verdict, then negative-tested
  against a nonexistent tag and the retired `v5.6a` tag to confirm the fixed
  checks still fail where they should. Lesson repeated: any check assembled by
  string concatenation of heredocs needs its own smoke test, not just a green
  run against the one case that was in front of me when I wrote it.

- **2026-08-23: `stapler validate` is not a usable check.** Measured on one
  dmg in one session: **0.3s** cached, **30s** warm, and **60s then exit 68**
  cold. It downloads from Apple's CloudKit, so it intermittently reports a
  correctly stapled dmg as bad. The tracker briefly used it and flickered red on
  a dmg that was fine. `notarize` now writes **`.notarize-run.json`** pinning the
  dmg by sha256 after the staple and the validate have both passed under
  `set -e`, and the tracker checks that receipt plus a local `spctl` instead.
  Deterministic, 0.3s. A check that intermittently cries wolf is one you learn
  to ignore, which is worse than not having it.

- **2026-08-23: the shareable link had been sending people to a page with
  nothing on it.** `gilly.space/jhv` (and the `/JHV` duplicate, both now forwarding to `/hfstudio`) redirected to
  `releases/tag/v5.6.0-punch-preview`, retired when the release was retagged.
  That URL still returns **200**, because GitHub renders a page for any tag that
  exists, so every naive check passed. It is a bare tag page: no release, no
  assets. Anyone following the link Gilly had sent to collaborators found
  nothing to download, and had done for weeks. Fixed by pointing both copies at
  the **`/releases` index** rather than a tag, so it cannot go stale again. The
  tracker's `live` check now follows the redirect and asserts the destination
  actually offers the dmg; the old version only checked for a 200 and was
  therefore incapable of failing.

- **2026-08-23: the release tag did not describe the release.**
  `v5.6a-coronal-research` pointed at `4d321978a`, a commit by Bogdan Nicula on
  `origin/master` that is **not an ancestor of `demo-all`** at all. Anyone
  checking out "the source for this release" got upstream code containing none
  of the fork's features. No tag had ever marked a shipped `demo-all` build.
  This is why releases are now tagged at the build commit, and why `publish`
  cuts and pushes that tag itself rather than trusting one to already exist.

- **2026-08-23: the `jhv-notary` credentials stopped working (HTTP 401).**
  `xcrun notarytool history --keychain-profile jhv-notary` returned "Invalid
  credentials. Username or password is incorrect." The keychain item still
  exists; the app-specific password behind it is no longer valid. Apple expires
  or invalidates these (a password revoked at appleid.apple.com, an Apple ID
  password change, or a very old token). Nothing in the build is wrong and
  rebuilding does not help. Fix, and it needs Gilly's Apple ID:

  1. Generate a new app-specific password at <https://account.apple.com>,
     Sign-In and Security, App-Specific Passwords.
  2. `xcrun notarytool store-credentials jhv-notary --apple-id "gilly@nwra.com" --team-id UB45PPC2JS --password "<new-app-specific-password>"`
  3. `xcrun notarytool history --keychain-profile jhv-notary` should list
     submissions rather than 401.

  Until then `notarize` cannot run, and **`publish` must not be run either**:
  it would upload the fresh zip and guide next to the *July* dmg, which is the
  2026-07-14 failure repeated deliberately.

- **2026-08-23: the jar on disk recorded revision 13211 while `HEAD` was 13215.**
  Found while building this runbook. The jar had been built from the working
  tree before those four commits were made, so it carried the *previous*
  commit count. Functionally the same code, but a build whose recorded
  provenance points at the wrong commit cannot be reasoned about later. Rebuild
  after committing, and check the manifest (step 2).

- **2026-09-15: the tooling moved into the application repository for 0.8.**
  `preview-deploy` assumed the source at `../jhv-demo`, and that worktree was
  being removed. The tooling now lives in `release/`, builds from the repository
  root, reads the version from `VERSION`, tags `v<version>`, names the assets
  `HFStudio-<version>.*` and the guide `HFStudio-Guide.*`, and publishes
  versions below 1.0 as pre-releases. `RELEASE_TAG` is gone because
  `VERSION` now supplies the tag; `publish` still refuses an existing release.
  At the same time the root `README.txt` that `repackage` copied into the zip
  had moved to `archive/preview/` (commit `65b4bbbf9`), which would have aborted
  `package` under `set -e`. `repackage` now copies a root `README.txt` or
  `README.md` if one exists and warns loudly if neither does.

- **2026-09-18: a trailing newline in `VERSION` broke the bundle.** Bumping
  to 0.8.1 wrote the file with the newline most editors add; `build.xml`
  loaded it verbatim into the jar manifest as a blank line after `version:`,
  and a blank line ends a manifest's main section. The packaged app could not
  find `org.helioviewer.jhv.HFStudio`. `notarize`'s own launch test caught it
  before anything went to Apple. `build.xml` now strips line breaks from
  `VERSION` (`0c7ae4192`).

- **2026-09-18: `notarize` failed with "No Keychain password item found for
  profile: jhv-notary" because the screen had locked.** The same profile had
  worked twenty minutes earlier. `notarytool` keeps the credential in the
  data-protection keychain, which is unreadable while the screen is locked,
  even though `security show-keychain-info` reports the login keychain
  unlocked. Nothing is wrong with the credential; unlock and rerun. An
  unattended overnight release has to wait for a login, and did: a watcher
  polled `CGSSessionScreenIsLocked` and started `notarize` at the next unlock.

- **2026-09-18: `publish` does not check that the dmg is notarized.** It
  attaches whatever `HFStudio-<version>.dmg` exists in `release/`. The failed
  run above left a signed but un-notarized 0.8.1 dmg there, which `publish`
  would have shipped to collaborators' Macs for Gatekeeper to reject. It was
  renamed aside by hand. Until `publish` verifies `.notarize-run.json`'s
  sha256 against the dmg, check with `spctl` (step 4) before publishing.

- **2026-09-23: `notarytool submit --wait` died with `Bus error: 10` mid-upload,
  and a submission that never arrived looked like one Apple was slow on.** Both
  0.8.3 dmgs got a `Submission ID received`, then the tool crashed. `notarytool
  info` reported the IDs as `In Progress` for over an hour, which read as a
  long Apple queue, and they later answered "Submission does not exist" because
  the upload had never completed. A watcher that treated a missing status line
  as still pending then polled them for 13 hours; the Deploy session caught it.
  Resubmitting the same dmgs **without** `--wait` printed `Successfully uploaded
  file`, and both were Accepted within two minutes. So: an ID alone does not
  mean the upload finished; only `Successfully uploaded file` does. If the tool
  crashes, resubmit without `--wait`, poll `notarytool info <id>`, and treat
  "does not exist" as a failure, never as pending. Then staple, validate,
  `spctl`, and write `.notarize-run.json` by hand as `notarize_mac` would.

- **2026-10-02: `publish` now proves what it attaches, closing the 2026-09-18
  entry above.** `deploy_release.sh publish` runs `preflight_publish` first and
  refuses (exit 2, one `!!` line per reason, each naming the step to rerun)
  unless every dmg it would attach has a receipt whose `dmg_sha256` is the
  file's and whose `build_sha` is HEAD, `spctl` accepts it, HEAD is a clean
  `master` equal to `origin/master`, the jar's manifest revision is HEAD's
  count, the tag is absent or already at HEAD, and it is not Friday afternoon.
  `publish --dry-run` prints the gate text for step 6, and the asset names
  moved into `release/assets.txt`. `extra/test/test_release_assets.py` shows
  every refusal firing in a throwaway repository.

- **2026-10-02: notarization records what it submitted, and the tracker grades every
  asset, closing the 2026-09-23 entry above.** `notarize` submits without `--wait`,
  keeps the id in `release/.notarize-pending.json`, polls, fails on "does not exist"
  after one re-poll, and `notarize-resume` finishes a pending submission. Before
  Apple sees anything, `verify_signatures.sh` proves team and hardened runtime on
  every Mach-O, and the entitlements are a tracked file. The tracker's checks are
  Python functions with PASS, FAIL or UNCHECKED, `--selftest` shows each one
  failing on a bogus tag, and it now grades the Intel dmg, the CI run, every asset
  in `release/assets.txt` and the page's fallback links. `release/ship.sh` runs the
  procedure as phases. Tests: `extra/test/test_release_assets.py`.

- **2026-10-11: 0.8.6 took four tries to notarize, one fix to launch, and a day to
  reach Intel Macs.** (1) The upload to Apple's S3 bucket died with `Connection reset
  by peer` (`NWError 54`), on a phone hotspot and on wifi alike, sometimes after a
  few parts, while ordinary uploads ran at 243 Mbps; with S3 acceleration notarytool
  crashed with a bus error, as on 2026-09-23. Pausing Bitdefender's network
  protection (`com.bitdefender.cst.net.dci`) let the second try through, and the next
  morning both dmgs uploaded first time. `notarytool submit` now
  passes `--no-s3-acceleration`. A locked screen stopped two runs as before
  (2026-09-18). (2) The app inside the first notarized dmg threw
  `NoClassDefFoundError: java/net/http/HttpClient` a second after launch: the new
  feedback code was the first user of `java.net.http`, which the trimmed runtime in
  `make-runtime.sh` did not carry, and the dev build runs on the full JDK, so `ant
  test` could not see it. Only step 5 caught it; the dmg was never published.
  `test_runtime_modules.py` now checks the module list. (3) A 60 s `notarytool info`
  timed out on an Accepted submission; `notarize-resume` finished it. (4) The release
  went out without its Intel dmg although `release/.jdk-x64` was on the Mac, because
  the steps followed named only the Apple Silicon notarize; Intel Macs were sent to
  the zip and Java. The Intel dmg was built, smoke-tested under Rosetta and added
  to v0.8.6 the next morning (no `--clobber`), with the notes' Intel paragraph
  changed to the wording `publish` writes when it exists. `publish` now refuses a
  release with no Intel dmg wherever `release/.jdk-x64` exists
  (`test_release_assets.py`).

- **2026-10-21: 0.8.7 took four prepare runs and two hand steps.** (1) From Gilly's
  home, `notarytool submit` failed with `HTTPClientError.connectTimeout`: his shell
  profile falls back to the NWRA web-filter proxy whenever a quick probe fails at
  shell start, so the release shell went through the office filter from home. It
  worked with the proxy variables unset for that one command. Even then Apple's
  timestamp server needed several retries per signature, and one Intel upload
  timed out; the next prepare got both dmgs accepted, and `notarize-resume` finished
  an Intel status poll that timed out. (2) The tracker's dmg row failed after a
  prepare that built both dmgs: each notarize rebuilds `HFStudio.jar` first, so the
  jar is always newer than the Apple Silicon dmg, and the row compares mtimes
  (#84). With Gilly's yes, the jar was rebuilt at the same commit, the zip
  repackaged and both dmgs touched; their receipts (sha256 and commit) were
  unchanged. (3) The IAS Helioviewer mirror was down all afternoon, and both
  `smoke_dmg.sh` and package.yml's Intel judge fail on any SEVERE line, so a
  `LoadSources` connect timeout to a third-party server failed the gate and turned
  the release's package run red. Gilly smoke-tested the dmg by hand, and the gate
  text came from `deploy_release.sh publish --dry-run`. Both checks now let a data
  source's connect or read timeout through and still fail on any other SEVERE.

- **2026-10-28: the 0.8.8 Intel dmg was attached after the release, and `notarytool info`
  outran its 60 s alarm.** `ship.sh prepare` had not built the Intel dmg for 0.8.8 (no
  `release/.jdk-x64` in the release worktree), so the release went out without it and
  gilly.space's repinned Intel link returned 404. With Gilly's yes the dmg was built from the
  `v0.8.8` commit with `MAC_ARCH=x64 ./deploy_release.sh notarize`, smoke-tested with
  `smoke_dmg.sh`, and added with `gh release upload` (no `--clobber`). On the way, the dmg
  codesign and the first submit failed on network timeouts, and every `notarytool info` poll
  took about 61 s on this network, so the 60 s alarm killed each one and `notarize-resume`
  failed with "gave no status" although Apple had already accepted the submission. The alarm
  in `notary_poll` is now 180 s. Before `prepare`, check that `release/.jdk-x64` exists in the
  tree it runs from.
- **2026-11-03: release.sh could not be run by an agent at all, and asked a second question.** As merged
  in PR 134 it refused any Claude Code session and any run without a terminal, so the agent-driven release
  Gilly wanted had no path; and its site step ran `release_pr.py` without `--yes`, which asks y/N before the
  push on a terminal and stops (exit 2) without one, so even a terminal run asked twice. Fix: `--confirm
  v<version>` carries Gilly's written yes for that tag, and the site step passes `--yes` under the same yes.
