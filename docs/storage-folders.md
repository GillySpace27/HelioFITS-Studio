# Storage folders

Three folders can be large: the exports (`~/HFStudio/Exports`, movies, screenshots, Send to Python
folders and their `.hfrec` records), the persistent download cache (`~/HFStudio/FileCache`) and the
Helioviewer frames (`~/HFStudio/JPEG2000`, below). There is one of each on a computer, whatever Studio
writes to it ("One data folder per computer", below).
Settings, sessions and the log are one set per install, inside the same `~/HFStudio` ("Settings and sessions", below).

Settings > Storage chooses another place for any of them, for every Studio on the computer. The choice is kept in
`~/HFStudio/storage.properties` (keys `exports`, `filecache` and `jpeg2000`), a file of its own because the
folders are created before Settings is read. It takes effect at once in the Studio it is made in, and in another
one that is running at its next launch; `Directories.EXPORTS` and
`Directories.FILECACHE` ask `StorageFolders` on every call. An install with a home of its own that has a
`storage.properties` there with `exports` or `filecache` in it (made before the choice was shared, or by a script) keeps
following it, alone, until the folder is changed or reset in its Settings.

- **Missing drive.** A chosen folder that is missing or not writable is not fatal: the default folder
  is used for that session, Settings > Storage and the log say so, and the choice is kept for the next
  launch. A link at the default place whose target is missing (the old workaround) also no longer
  stops startup.
- **Move existing files** (`StorageMove`) moves every top-level entry as a unit, so an export stays beside
  its `.hfrec` / `.hfrec.json` and a `python-*` folder keeps its `hfrecord.json`. Cache files keep their
  hashed names. A file is deleted from the source only after the copy has the same length, nothing at
  the destination is overwritten, download temp files (`*.tmp`) stay, and overlapping folders are refused.
- With a FITS library, FITS downloads move into the library (one store, below), so the download
  cache holds only downloads in flight, files that are not FITS, and `library-moves.tsv`, which moves
  with the folder like any other file.
- Check: `extra/test/StorageFoldersCheck.java`.

## One data folder per computer

Every Studio on a computer (release, development, debug, whatever version or branch) keeps what it downloads and what it
exports in one place, `Directories.dataHome()` (Gilly, 2026-12-25; issue 451): `~/HFStudio`, also when
`HFS_HOME` names another install. `HFS_DATA` (or `-Dhfs.data`) names another folder, for a run that must not
touch the real one.

| Shared | One per install |
|---|---|
| `Exports` (with the `.hfrec` records), `FileCache`, `JPEG2000`, `Downloads`, `Models`, `Catalogs`, `storage.properties` | Settings, `States` and their Recovery snapshots, Templates, Studies, Timelines, kernels, Backups, Logs, the list of imported models |

### Settings and sessions

Each install has its own, but all of them are inside the one data folder (Gilly, 2026-12-30), never in a temporary
or other folder on the disk (`InstallHome`):

```
~/HFStudio/Settings, States, Templates, ...         the released Studio, as always
~/HFStudio/Installs/debug/Settings, States, ...     release/debug-build.sh
~/HFStudio/Installs/dev-<branch>/...                extra/dev-run.sh
```

`HFS_HOME` (or `-Dhfs.home`) names the install. A folder inside the data folder is used as it is. Any other folder only
gives its name, so `HFS_HOME=~/HFStudio-debug` means `Installs/debug`, and a folder somewhere else gets `Installs/<name>-<a few
digits of its path>`. The one exception is a run that also sets `HFS_DATA`, which keeps wholly to the folders it is given (a
test, the smoke launch of a build).

What an install had in its earlier folder (`~/HFStudio-debug`) is copied at its first launch: settings, sessions and their
Recovery snapshots, templates, studies, timelines, kernels, reports not sent yet and the list of imported models. The
settings that point to one of those files (the open session, recent ones, the sessions folder) point to the copy. The
originals stay as they were; logs and backups are not copied. When a file cannot be copied (a full disk), Studio goes on with
the earlier folder and tries again at the next launch. `brought-from.txt` in the new folder says where the files came
from, and that it is done. Files that a session opens from the earlier folder are not copied (its `Downloads`, 3D models imported into
`Models/imported`), so keep that folder while a session names one. Check: `extra/test/InstallHomeCheck.java`.

### What is shared

The left column holds only things every version reads the same way and that are added to, never rewritten. The right
column is not shared on purpose: a session or setting written by a newer build may not be readable by an older one
(sessions of other installs open from File > Open Recent > From Other Installs, below).

What an install with a home of its own had before is brought over by `OneStore`, which only copies. The
originals are never changed, moved or deleted; a copy is compared with its original byte for byte before it gets its
name; and nothing already in the shared folder is replaced.

- **Downloads, catalogues:** one file at a time, when Studio asks for one that is not in the shared folder and an older cache on
  the computer has it (this install's own, or another's). A cache nobody uses again takes no space, and with
  less than 2 GB left a file is read where it is instead of copied. The Cache
  Manager's list shows the shared cache only, so an older one's files appear there as they are used. 3D models are read
  where they are.
- **Downloads by hand** (a layer's or a timeline's download button) go to `~/HFStudio/Downloads`. The Open dialogs start there
  until a file was opened from another folder (`path.local`). Files in an install's earlier `Downloads` stay there, and
  a session that names one still opens it. On Windows this folder is in the temporary folder, as before.
- **Exports:** once, in the background at launch, into a folder named after the install (`Exports/From HFStudio-debug`),
  each beside its record. What was copied is listed in `exports-brought.tsv` in the install's own home: a copy that was
  interrupted goes on at the next launch, and an export deleted from the shared folder stays deleted. Nothing is copied when
  less than 5 GB would be left free, or while the chosen drive is not connected; Settings > Storage says so.
- **The size cap** (Settings > Storage, Download cache limit) is one for the computer too (`cache.maxGB` in the shared
  `storage.properties`). A file named by a session of any install found on the computer is not evicted, and if one of
  those sessions cannot be read nothing is. A release up to 0.9.4 with a cap set looks at its own sessions only.
- **Several copies at once** is safe: downloads are written under a name of their own and renamed when whole, and
  `library-moves.tsv` is appended to a line at a time and read again when it has grown.
- Checks: `extra/test/OneStoreCheck.java` (a debug install, a regular one in a second process, and an older one),
  `StorageFoldersCheck.java`, `CacheCapCheck.java`.

## The Cache Manager app

It is retired (Gilly, 2026-12-30). Studio does not use the separate HelioFITS Cache Manager app any more (issue 451). What it did is in Studio: New Image
Layer finds and downloads, and the Cache Manager window shows, verifies, imports and deletes. Every Studio package
carries its own HelioFITS Core. The library the app made is the same library and is used as it is. A
build from source, which carries no core, takes in this order: `HFCORE_CORE`, the core in the installed Studio
(`/Applications` or `~/Applications`), and last the app's, where it is still installed. The setting `fits.core`, which
chose between Studio's core and the app's up to 0.9.4, stays in the settings file and is not read.

## One store for FITS downloads

With a FITS library (HelioFITS Core), the library is the one place a downloaded FITS file is kept
(Gilly, 2026-11-07). `LibraryStore` and `FitsCoreIngest.consume`:

- A finished download is handed to the core with `ingest.path` and `consume: true` (pyHelioFITS
  schema 6): the core moves it into its store, or deletes it when the store already has the same
  bytes, and records the URL in `file_sources`. `NetFileCache` then hands out the library's path.
- A FITS file still in `~/HFStudio/FileCache` moves the first time it is asked for, and at launch the
  whole cache moves once per library (`fitscore.cacheMoved` in Settings). Each move is written to
  `FileCache/library-moves.tsv` (cache name, library path, library root), so files whose URL Studio no
  longer knows are found again by their cache name, which is a function of the URL. A line about
  another library root (one used before Choose Folder...) is not followed.
- Lookups need no running core: `library-moves.tsv` first, then `file_sources` in the index, read-only
  (`FitsLibrary.bySource`). A hit whose file is gone is a miss and the file downloads again.
- No library, the library's drive not connected, or a core without `consume`: downloads stay in
  FileCache, as before 0.9.2, and an older core still gets a copy (`offer`).
- Check: `extra/test/LibraryStoreCheck.java` (with `HFCORE_CORE` set it also moves a file through a
  real core).

### Library folder and status (Settings > FITS Library)

- **Choose Folder...** runs `hfcore --library DIR --json init` (`FitsCoreIngest.useLibrary`): it opens
  the library in DIR, or makes one in an empty or new folder, and points HelioFITS Core's config at
  it. A folder holding other files is refused. Core's `location_warnings` (sync service folders,
  Documents or Desktop under iCloud, network filesystems) are shown. The library used before is not
  moved or emptied; the cache then moves into the new library once (`importCacheInBackground`).
- **Status.** The tab names one case and its fix: on; set to a folder that is not there now (connect
  the drive, or choose another folder); none yet with a core (Choose Folder...); no core (Studio
  works without one; the release packages include it: the Mac app since 0.9.1, the Windows and Linux
  packages from 0.9.2 (`release/bundle_core.py`); a build from source needs `HFCORE_CORE`).
- **Made by itself on macOS** (`LibraryStore.autoCreate`): the first FITS download makes
  `~/HelioFITSLibrary` when HelioFITS Core has no config at all, the folder is absent or empty, and a
  core is found. Once per computer (`fitslibrary.autoCreated` in Settings), with one notice.
- Not built yet: **Move library** (moving the files of a library to another place). Today that is:
  quit Studio, move the folder, then Choose Folder... at the new place.

## One store for Helioviewer frames (JPEG 2000)

Frames streamed from a Helioviewer server are kept once per computer, for every Studio on it: release,
development and debug builds, whatever home each has (Gilly, 2026-12-25). `JPIPStore`, one file per frame:

```
~/HFStudio/JPEG2000/v1/frames/<server>/<source id>/<yyyy-MM-dd>/<epoch ms>-L<level>.bins
~/HFStudio/JPEG2000/v1/movies/<request>.head
```

- **Where.** `Directories.dataHome()`: `~/HFStudio`, also when `HFS_HOME` gives the install another home. `HFS_DATA`
  (or `-Dhfs.data`) names another folder, for a run that must not touch the real one. Settings > Storage can move the
  frames to another drive; that choice is for every install, so it is kept in the shared folder's
  `storage.properties` (key `jpeg2000`), and a drive that is not connected means the default folder for now.
- **Several copies at once.** There is no lock. A file is written under `v1/tmp` and moved into place whole, so a reader
  sees all of it or none. Each has a checksum: a damaged one counts as missing and the next download replaces it. A new
  format gets a folder beside `v1`, so an older Studio never meets a file it cannot read.
- **Nothing expires.** Frames go when someone deletes them: the Cache Manager's Helioviewer tab (one source at a time)
  or Settings' Clear Cache (all). There is no size limit; saving stops while less than 2 GB is free on that drive.
- **Without the server.** `movies/` keeps what the server said a request is made of (`JPIPMovieHead`: the headers of its
  frames and the address of its stream). While the server answers, it is asked, because a request that reaches up to now
  gets more frames later; when it cannot be reached, a request opened before by any install opens from disk.
- **What was there before.** Up to 0.9.4 each install kept its own cache, `Cache/JPIPStream-7` in its home, which one
  running copy locked, and which dropped frames after a week without use, past 8 GB, or when Studio did not quit cleanly.
  At launch `JPIPImport` copies each of these (this install's, the regular one's, the other installs' below), opens the
  copy and saves its frames in the store, also those older than a week. The old cache is never changed or deleted: a
  release that is still used, or gone back to, finds it as it left it, and after it was used again its new frames are
  brought in (at most once a day). A cache that is open, or was not closed properly, is left for another launch, and so is
  one there is no room to copy. Once no older release is used, `Cache/JPIPStream-7` can be deleted by hand.
- Checks: `extra/test/JPIPStoreCheck.java`, `JPIPImportCheck.java` and `JpipReopenCheck.java` (three installs, a made-up
  Helioviewer server, and the server gone).

## Other installs on this computer

Each install keeps its own home (see `Directories.HOME`), but the FITS library is shared, so only the
index of what was moved into it differs. `io/Siblings` reads, never writes, the other installs found at
`~/HFStudio/Installs/*`, `~/HFStudio*`, `~/hfs-rc/*`, the shared data folder and the folders listed in `siblings.paths`: the older ones' own
`FileCache` with its `library-moves.tsv`
(so a download another build has, or moved into the same library, is found, not fetched again), their
`recentSessions` and `States/` (File > Open Recent > From Other Installs; opened with no save target).
"Import Into This Install" copies their recent sessions and cache locations here, never overwriting.
Settings > Storage turns it off (`siblings.enabled=false`). Check: `extra/test/SiblingsCheck.java`.
