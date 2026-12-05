#!/bin/sh
# Run the dev build with a throwaway home that still sees Gilly's data:
#   - the HelioFITS Core library (what the Cache Manager app downloads), found through HFCORE_HOME,
#     because a build with another user.home looks for Core's config.json under that home and finds none;
#   - the download cache (~/HFStudio/FileCache), shared through storage.properties' filecache key.
# Settings, sessions, autosave and the JPIP image cache stay in the throwaway home: two copies cannot
# share a JPIP cache (the second cannot take its lock and every image read fails, see CLAUDE.md).
#
#   ant jar && extra/dev-run.sh [studio args]
#   DEV_HOME=/tmp/hfshome extra/dev-run.sh      reuse a home (its JPIP cache) across launches
cd "$(dirname "$0")/.." || exit 1
real=$HOME
dev=${DEV_HOME:-$(mktemp -d)}
mkdir -p "$dev/HFStudio"
# a home that already chose its own folder keeps it
grep -qs '^filecache=' "$dev/HFStudio/storage.properties" ||
    printf 'filecache=%s\n' "$real/HFStudio/FileCache" >> "$dev/HFStudio/storage.properties"
if [ -z "${HFCORE_HOME:-}" ] && [ "$(uname)" = Darwin ]; then
    HFCORE_HOME="$real/Library/Application Support/HelioFITS Core"
    [ -f "$HFCORE_HOME/config.json" ] || HFCORE_HOME="$real/Library/Application Support/Heliad"  # name before the rename
fi
[ -z "${HFCORE_HOME:-}" ] && [ -f "${XDG_CONFIG_HOME:-$real/.config}/hfcore/config.json" ] && HFCORE_HOME="${XDG_CONFIG_HOME:-$real/.config}/hfcore"
export HFCORE_HOME
echo "dev home: $dev (library config: ${HFCORE_HOME:-none})" >&2
JAVA_TOOL_OPTIONS="-Duser.home=$dev ${JAVA_TOOL_OPTIONS:-}" exec ./run.sh "$@"
