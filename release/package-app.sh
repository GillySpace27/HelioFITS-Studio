#!/bin/bash
# Package HelioFITS Studio for Windows or Linux with its own Java, so nobody has to install anything:
# the counterpart of what `deploy_release.sh notarize` builds for the Mac.
#
#   release/package-app.sh windows|linux|linux-arm64|macos-x64 [image|archive]     (run from the repository root, after `ant jar`)
#
# With no second argument it builds the app-image and archives it. `image` stops before the archive
# and `archive` archives the pkg-out/HFStudio already there (it needs only VERSION and this
# script), so CI can sign the Windows files in between, in a job that builds nothing (package.yml).
#
# jpackage only builds for the system it runs on, which is why this runs in CI
# (.github/workflows/package.yml) rather than on the Mac. Output, named so the download page's
# platform tiles recognise it:
#   HFStudio-<version>-windows.zip     unzip anywhere, run HFStudio\HFStudio.exe
#   HFStudio-<version>-linux.tar.gz    untar anywhere, run HFStudio/bin/HFStudio
#   HFStudio-<version>-linux-arm64.tar.gz    the same for ARM64 (aarch64) Linux, built on that platform
# An app-image rather than an installer: no WiX toolchain, no admin rights, nothing to uninstall.
# macos-x64 builds an UNSIGNED pkg-out/HFStudio.app and no archive: it exists so CI can start the
# Intel Mac build on an Intel Mac. The dmg people download is built and signed by
# `MAC_ARCH=x64 deploy_release.sh notarize`, which stages it the same way.
set -euo pipefail
OS="$1"
STEP="${2:-all}"
case "$OS" in windows|linux|linux-arm64|macos-x64) ;; *) echo "usage: $0 windows|linux|linux-arm64|macos-x64 [image|archive]" >&2; exit 2 ;; esac
case "$STEP" in all|image|archive) ;; *) echo "usage: $0 windows|linux|linux-arm64|macos-x64 [image|archive]" >&2; exit 2 ;; esac
VERSION="$(tr -d '[:space:]' < VERSION)"
# jpackage, jlink and the bundled Python all come out for the machine this runs on, so a wrong name
# would be a package that cannot start.
case "$OS-$(uname -m)" in
    linux-aarch64)    echo "!! this is an ARM64 machine: use linux-arm64" >&2; exit 1 ;;
    linux-arm64-aarch64) ;;
    linux-arm64-*)    echo "!! linux-arm64 is packaged on an ARM64 Linux machine, not on $(uname -m)" >&2; exit 1 ;;
esac

if [ "$STEP" != archive ]; then
[ -f HFStudio.jar ] || { echo "!! no HFStudio.jar: run 'ant jar' first" >&2; exit 1; }

rm -rf pkg-out; mkdir -p pkg-out
# Everything jpackage bundles is the classpath: the main jar and the dependency jars, with only
# this platform's natives (stage-app.sh). AppInit unpacks them at start.
release/stage-app.sh "$OS" pkg-stage

# The icon, per platform. make_app_icon.py has already drawn each one: the .icns and the .ico
# both carry one artwork per size, so a 16 pixel icon is not a shrunken copy of the 1024 one. The
# macOS bundle built here is for checking, never for shipping, so it does not get the asset catalog
# that deploy_release.sh compiles into the signed one.
case "$OS" in
    windows)   ICON=release/HFStudio_icon.ico ;;
    macos-x64) ICON=release/HFStudio_icon.icns ;;
    *)         ICON=resources/images/HFStudio_icon_512.png ;;
esac
[ -f "$ICON" ] || { echo "!! no icon at $ICON: run release/make_app_icon.py" >&2; exit 1; }

# A .app runs with its working directory at /, so the Metal host dylib cannot be found beside the
# app; it goes into the main jar at the resource path AngleLibraries reads, as deploy_release.sh
# does. Built for both architectures by `ant jar`.
if [ "$OS" = macos-x64 ]; then
    tmp="$(mktemp -d)"; mkdir -p "$tmp/jhv/macos-amd64"
    cp lib/natives-macos/libjhvmetalhost.dylib "$tmp/jhv/macos-amd64/"
    ( cd "$tmp" && jar uf "$OLDPWD/pkg-stage/HFStudio.jar" jhv/macos-amd64/libjhvmetalhost.dylib )
    rm -rf "$tmp"
fi

# The same trimmed runtime as the Mac bundle: see make-runtime.sh for what is in it and why.
release/make-runtime.sh pkg-runtime

# The same launch options as the Mac bundle. The jar's manifest says Add-Exports, but that is only
# honoured for `java -jar`; a native launcher starts the main class and needs them spelled out.
# jpackage on macOS refuses a version whose first number is zero; the bundle is never shipped.
APP_VERSION="$VERSION"; [ "$OS" = macos-x64 ] && case "$VERSION" in 0.*) APP_VERSION=1.0.0 ;; esac
jpackage --type app-image --name HFStudio --app-version "$APP_VERSION" \
    --input pkg-stage --main-jar HFStudio.jar --main-class org.helioviewer.jhv.HFStudio \
    --java-options "--enable-native-access=ALL-UNNAMED" \
    --java-options "--add-exports=java.desktop/sun.awt=ALL-UNNAMED" \
    --java-options "--add-exports=java.desktop/sun.swing=ALL-UNNAMED" \
    --icon "$ICON" \
    --runtime-image pkg-runtime \
    --dest pkg-out

if [ "$OS" = windows ]; then
    # The bundled JPEG 2000 decoder imports vcruntime140.dll. The JVM loads the copy in its own
    # runtime first, and Windows then reuses it, so a machine without the Visual C++
    # redistributable still decodes. That holds only while the runtime carries the file, which
    # after trimming means only while jlink keeps it with java.base.
    [ -f pkg-out/HFStudio/runtime/bin/vcruntime140.dll ] \
        || { echo "!! the bundled runtime has no vcruntime140.dll; OpenJPEG would not load on a bare Windows" >&2; exit 1; }
    # The first thing someone sees after unzipping: how to start it, that it must be extracted first,
    # and that it needs no admin rights. CRLF so Notepad on any Windows shows the lines.
    sed 's/$/\r/' release/windows-readme.txt > "pkg-out/HFStudio/README.txt"
fi
# HelioFITS Core, the FITS library engine behind Use FITS, at the commit release/fits-core.txt pins,
# where FitsCoreIngest.studioCore looks for it (the Mac app gets it from deploy_release.sh).
if [ "$OS" = windows ]; then
    python release/bundle_core.py windows pkg-out/HFStudio/heliofits-core
elif [ "$OS" = linux ] || [ "$OS" = linux-arm64 ]; then
    python3 release/bundle_core.py linux pkg-out/HFStudio/lib/heliofits-core
fi
fi

if [ "$OS" = macos-x64 ]; then
    echo "==> pkg-out/HFStudio.app (unsigned, for testing) $(du -sh pkg-out/HFStudio.app | cut -f1)"
    exit 0
fi
if [ "$STEP" = image ]; then
    echo "==> pkg-out/HFStudio (not archived)"
    exit 0
fi
[ -d pkg-out/HFStudio ] || { echo "!! no pkg-out/HFStudio to archive: run '$0 $OS image' first" >&2; exit 1; }
rm -f "HFStudio-$VERSION-$OS".*
if [ "$OS" = windows ]; then
    ARCHIVE="HFStudio-$VERSION-windows.zip"
    ( cd pkg-out && 7z a -tzip -mx=7 "../$ARCHIVE" HFStudio > /dev/null )
else
    ARCHIVE="HFStudio-$VERSION-linux.tar.gz"
    [ "$OS" = linux-arm64 ] && ARCHIVE="HFStudio-$VERSION-linux-arm64.tar.gz"
    tar -C pkg-out -czf "$ARCHIVE" HFStudio
fi
echo "==> $ARCHIVE ($(du -h "$ARCHIVE" | cut -f1))"
