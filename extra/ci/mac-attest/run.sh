#!/bin/bash
# Run the macOS arm64 checks for one commit, as the hosted macos-arm64 job in checks.yml does:
# ant test, then the OpenJPEG decode check against the dylib we ship. Called by attest.py poll,
# under the dedicated CI user, in a clone that belongs to that user alone (so the clean below
# touches nothing of Gilly's). Exit status 0 only when both pass.
set -u
SHA=$1
ROOT=${MAC_CI_ROOT:-$HOME/hfstudio-mac-ci}
REPO=$ROOT/repo
[ -d "$REPO/.git" ] || git clone -q --filter=blob:none https://github.com/GillySpace27/HelioFITS-Studio.git "$REPO" || exit 1
cd "$REPO" || exit 1
git fetch -q origin "$SHA" && git checkout -q --force --detach "$SHA" && git clean -q -ffdx || exit 1

export JAVA_HOME=${JAVA_HOME:-$(/usr/libexec/java_home -v 25)}
export PATH="$JAVA_HOME/bin:/opt/homebrew/bin:/usr/local/bin:$PATH"
echo "commit $SHA, $(java -version 2>&1 | head -1), $(sw_vers -productVersion) $(uname -m)"

mkdir -p natives
unzip -j -o -q lib/jhv/jhv-natives-macos-arm64.jar 'jhv/macos-arm64/*' -d natives || exit 1

ant test; rc=$?

# -Djhv.openjpeg names the shipped dylib so Homebrew's openjpeg cannot shadow it.
CP="bin:extra/test-classes:resources:$(find lib -name '*.jar' | tr '\n' ':')"
java -Djhv.openjpeg="$PWD/natives/libopenjp2.dylib" -cp "$CP" \
     org.helioviewer.jhv.view.j2k.opj.OpenJpegDecodeCheck | tee decode.log
if grep -q SKIPPED decode.log; then
  echo "FAIL OpenJPEG did not load from the dylib we ship"
  rc=1
fi
exit $rc
