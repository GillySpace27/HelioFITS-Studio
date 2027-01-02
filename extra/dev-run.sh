#!/bin/sh
# Run the dev build beside the installed Studio, with everything in the one data folder, ~/HFStudio
# (docs/storage-folders.md):
#   - downloads, exports and Helioviewer frames are the ones every Studio on this computer shares;
#   - settings, sessions, autosave and logs are this branch's own, in ~/HFStudio/Installs/dev-<branch>,
#     and are there again at the next run. A second run of a branch while the first is open gets
#     dev-<branch>-2, as one folder cannot serve two running copies.
#
#   ant jar && extra/dev-run.sh [studio args]
#   DEV_NAME=clean extra/dev-run.sh         another folder of its own: ~/HFStudio/Installs/dev-clean
#   HFS_DATA=/tmp/x extra/dev-run.sh        a run that keeps away from ~/HFStudio altogether
cd "$(dirname "$0")/.." || exit 1
name=${DEV_NAME:-$(git rev-parse --abbrev-ref HEAD 2>/dev/null || echo build)}
name=dev-$(printf %s "$name" | tr -c 'A-Za-z0-9._-' '-')
base=${HFS_DATA:-$HOME/HFStudio}/Installs/$name
dev=$base
n=1
while pid=$(cat "$dev/dev-run.pid" 2>/dev/null) && [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; do
    n=$((n + 1))
    dev=$base-$n
done
mkdir -p "$dev" || exit 1
echo $$ > "$dev/dev-run.pid" # the exec below keeps this process id for Studio
echo "settings and sessions: $dev" >&2
HFS_HOME="$dev" exec ./run.sh "$@"
