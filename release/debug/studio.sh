# Debug-build target: HelioFITS Studio. Sourced by release/debug-build.sh; defines what is specific to this app.
# A new target (Peek, pyHelioFITS) is one file like this: set the four variables, define target_build.
TARGET_REPO=GillySpace27/HelioFITS-Studio
TARGET_NAME="HelioFITS Studio"
# Settings and sessions, in the one data folder (docs/storage-folders.md); survives rebuilds, the app bundle does not.
# Studio copies what an earlier debug build had in ~/HFStudio-debug at its first launch here.
TARGET_DATA="$HOME/HFStudio/Installs/${HFS_DEBUG_NAME:-debug}"
TARGET_ENV="HFS_HOME=$TARGET_DATA"                      # Directories.homeOverride reads this
TARGET_READY='ls "$TARGET_DATA"/Logs/*.log'   # evidence the app came up against its data folder

# target_build <clone> <outdir> <tag>: leave "$outdir/$TARGET_NAME.app" built from the clone's checked-out tree.
target_build() {
    local clone=$1 out=$2 tag=$3 ver dmg mnt core_cache seed_core
    ver=$(tr -d '[:space:]' < "$clone/VERSION")
    core_cache="${HFS_DEBUG_ROOT:-$HOME/hfs-rc/debug}/.core-cache"
    seed_core="$out/$TARGET_NAME.app/Contents/Resources/heliofits-core"
    # The build smoke-launches the app: give it a throwaway home so it cannot write into the real ~/HFStudio.
    if [ "${FAST:-0}" = 1 ]; then
        ( cd "$clone" && HFS_CHANNEL=debug HFS_UNSIGNED=1 HFS_FAST_DEBUG=1 \
            HFS_APP_OUT="$out" HFS_CORE_CACHE_DIR="$core_cache" HFS_CORE_SEED_DIR="$seed_core" \
            HFS_HOME="$clone/.smoke-home" HFS_DATA="$clone/.smoke-home" release/deploy_release.sh notarize ) || return 1
        rm -rf "$clone/.smoke-home"
        [ -d "$out/$TARGET_NAME.app" ] || { echo "!! no app at $out/$TARGET_NAME.app" >&2; return 1; }
        return 0
    fi
    rm -f "$clone/release/HFStudio-$ver.dmg"
    ( cd "$clone" && HFS_CHANNEL=debug HFS_UNSIGNED=1 \
        HFS_CORE_CACHE_DIR="$core_cache" HFS_CORE_SEED_DIR="$seed_core" \
        HFS_HOME="$clone/.smoke-home" HFS_DATA="$clone/.smoke-home" release/deploy_release.sh notarize ) || return 1
    rm -rf "$clone/.smoke-home"
    dmg="$clone/release/HFStudio-$ver.dmg"
    [ -f "$dmg" ] || { echo "!! no dmg at $dmg" >&2; return 1; }
    cp "$dmg" "$HOME/hfs-rc/HFStudio-$ver-debug-$tag.dmg"
    mnt=$(mktemp -d)
    hdiutil attach -quiet -nobrowse -readonly -mountpoint "$mnt" "$dmg" || return 1
    rm -rf "$out/$TARGET_NAME.app"; mkdir -p "$out"
    ditto "$mnt/$TARGET_NAME.app" "$out/$TARGET_NAME.app"
    hdiutil detach -quiet "$mnt"; rmdir "$mnt"
}
