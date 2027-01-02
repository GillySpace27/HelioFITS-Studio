
# Revision history

Each new entry ends with a `[docs: ...]` pointer to where it is documented (`release/RELEASING.md`, "Docs pointers in the changelog"); the app and the release notes hide them.

## HelioFITS Studio 0.9.5 (unreleased)

### New
- Helioviewer (JPEG 2000) frames are kept once per computer and shared by every Studio on it, whatever its version, also while several are open. A session or an export record opens from disk in another build, and one opened before opens without a network. [docs: docs/storage-folders.md#one-store-for-helioviewer-frames-jpeg-2000]
- Those frames no longer expire after a week or past 8 GB. The Cache Manager has a tab that shows them and deletes them, and Settings > Storage can keep them on another drive. Frames saved by earlier versions are brought in at launch; the old cache stays as it was. [docs: docs/storage-folders.md#one-store-for-helioviewer-frames-jpeg-2000]
- Exports and their records, downloads, 3D models and star catalogues are kept in one folder per computer, ~/HFStudio, by every Studio on it, whatever its version. A release keeps them where it did; a debug or development build now exports to ~/HFStudio/Exports too, and copies what it exported before into a folder there named after it, leaving the originals. Settings and sessions stay one set per version, and those of a debug or development build are now inside the same folder, in ~/HFStudio/Installs; what it had elsewhere is copied there once. A folder chosen in Settings > Storage, and the download cache limit, are for every Studio on the computer. [docs: docs/storage-folders.md]
- A Simplified interface, View > Simplified Interface: the least-used controls are tucked away, never more than three clicks from the opening window. Menu items go to Advanced at the foot of the same menu, toolbar buttons to More, and panels and settings behind a "+ N more" row. A control that is not at its usual setting always stays on screen. The footer says which interface this is, and a click there changes it. An installation that already has settings stays as it was; a new one starts Simplified. [docs: docs/interface-modes.md]
- You choose what the Simplified interface hides: Settings > Keybindings has a Hide in Simplified column, a tick per command for its menu item and its toolbar button. Reset puts one back, shortcuts work either way, and Global Preferences carries the choices. A Quiet setting, in the footer's list and on the same tab, leaves out the "+ N more" rows, the Advanced menus and the hidden buttons in More too; the footer's Hidden controls... lists what is hidden. Scripts have `simplifiedSet`. [docs: docs/interface-modes.md#your-own-choice-of-what-is-hidden]
- Settings that only had a control of their own are commands now, 47 of them, so each can have a key, be run by a script and be hidden in the Simplified interface: the View menu's switches and HDR lists, the toolbar's pointer tools, Refresh and SAMP, the panels, and the settings behind "+ N more". A switch turns over, a list takes its next choice, a panel opens, and the picture says which. For a slider or a long list, Set a Value... in Settings > Keybindings makes a key for one value, such as Set Blend to 50%, as many as you like. No new command has a key until you give it one. Scripts also get disk_scale, surface_model, surface_from_image, each_observer and observer_sky in `viewSet`. [docs: docs/interface-modes.md#one-key-or-none]
- Beta features: unfinished features are hidden until Help > Show Beta Features is on. They then show in their own place marked "(beta)", and a Beta menu before Help lists them. The list so far: the whole-movie filters (radial and angular velocity, noise gate, temporal statistic), which earlier versions showed to everyone; the Pixels row of a layer's options (block mean or nearest sample, block size, Footprint), with layers still drawn by block mean and Footprint; Time-Height Map and Measure Region (Layers menu); Skip This Frame and Restore Skipped Frames (Movie menu); measuring a CME's front; the TIFF series export format; and the JHelioviewer scale. A layer that uses a whole-movie filter, or another pixel setting, keeps showing it, Restore Skipped Frames shows while any frame is skipped, and TIFF series stays in the Format list while it is the chosen format. [docs: docs/interface-modes.md]
- Helioradial: a JHelioviewer scale switch in the Projection palette (viewSet's jhv_scale) draws the disk at its true size and runs the field to the corner of the widest layer, so each radius sits where JHelioviewer's warp projections put it. With a wide field such as PUNCH the disk becomes very small, and the palette says so. Off as shipped. [docs: docs/commands.md]
- Linux: a package for ARM64 (aarch64) machines, HFStudio-<version>-linux-arm64.tar.gz, with its own Java like the others. It is checked on an ARM machine without a graphics card and has not been used on a desktop yet. [docs: README.md]
- The user manual has a page for going on in Python, From Studio to Python: which layers can be sent, what is in the files, how they differ from the picture, and `pyheliofits`, the package on PyPI that drives Studio from a script. The README and the Send to Python help point to it. [docs: manual/from-studio-to-python.md]
- Send to Python on a LASCO layer shown without its background also writes the background taken off each frame, in DN per second, to a `backgrounds` folder. The exported frames are unchanged and still have it; the code on the clipboard makes both, under two names, and the message says the files will not look like the picture. [docs: manual/from-studio-to-python.md]
- Track CME and Track Comet have a third way to follow a target, Track (Pin): the view moves with it at a fixed zoom, with no warp, so it stays where you framed it on screen and in exports while it evolves. Warp and Crop are unchanged. [docs: manual/views.md]
- Layers > Array for Python writes every image layer that is on as one array on one sky grid, a FITS file per frame, with matplotlib code on the clipboard: layers x rows x columns, or one flat array. The grid is the plane of the sky in solar radii, so images from Earth and from L1 line up. Raw counts are divided by the exposure time (this can be turned off); other units stay as they are. The original frames are written beside it. Scripts have it as `skyArray`. [docs: manual/from-studio-to-python.md]

- Background, "Build from this movie...": choose how the background is isolated: a percentile, the minimum, the k-th lowest, the median, a mean with outliers dropped, the stretch where each pixel changed least, or principal components. It now works on LASCO as well. Scripts can do the same with `layerBackground`. [docs: docs/punch-background.md]
- A background pair of your own is blended by the time Studio shows each frame at: DATE-AVG when the file has one, else DATE-OBS. Integer pixels the file marks as missing (BLANK) no longer count as values in a background. [docs: docs/punch-background.md]
- Raw STEREO COR1 and COR2 layers can take off NRL's monthly background images, scaled to each frame: Background, Source, "Downloaded: monthly". [docs: docs/punch-background.md]

### Changes
- The separate HelioFITS Cache Manager app is retired: its buttons are gone from Settings > FITS Library and from the Local FITS Library tab, and Studio always uses its own HelioFITS Core. Its library is used as before. [docs: docs/storage-folders.md]
- The code Send to Python puts on the clipboard opens every frame of a movie, in time order and one at a time, not the first alone. manifest.json lists the frames in time order and gives each its time. [docs: manual/from-studio-to-python.md]
- Send to Python on a JPEG 2000 layer says what to do instead: press the layer's FITS button, or load the data from VSO (FITS), Direct (FITS) or Local FITS Library. [docs: manual/from-studio-to-python.md]

### Fixed
- `displaySet` works in the Simplified interface: it could not find a View menu switch that was in the menu's Advanced. [docs: docs/commands.md]
- A sidebar section folded and opened again within a second no longer keeps the blink's highlight on its header. [docs: none]
- Switching filters holds the interface for less time: filtering now leaves two processor cores free for drawing. Filtering itself takes a few percent longer. [docs: none]
- macOS: a graphics library without the HDR projector-mirror functions no longer stops the image from appearing; the projector uses the ordinary mirror. [docs: none]
- VSO layers: when the archive answers with an error, Studio says so instead of "No data in range". When there really are no files, the message names the camera, the channel and the dates it asked for. [docs: none]
- Identify, comets in the movie's field: JPL is no longer asked over and over while a movie loads. The search waits until the movie has a time range, and after a failure it waits before asking about another one. [docs: none]

## HelioFITS Studio 0.9.4 (pre-release, 2026-11-26)

Includes the changes prepared as 0.9.3, which was never released. They are listed separately below; the git tag snapshot/0.9.3 marks that state.

### New
- Timelines: an IMAP (NASA SPDF) catalog, available at once with no server: merged hourly field, speed, density and temperature, SWAPI 1-minute proton and alpha plasma, and MAG 1-minute means (heavy; at most 14 days visible), plus an IMAP solar wind stack and a data-credit line when an IMAP band is selected. [docs: none]
- Timelines: each band's options have y-axis controls: typed Y min and max, Auto, Fit and Linear or Log, saved in sessions. [docs: none]
- Timelines: stacked panels can be reordered (drag a row by its grip, or use the arrow buttons) and resized (drag the gap between two panels; double-click it for equal heights). [docs: none]
- Timelines: event-interval lanes above the plot, one lane per kind of event on the shared time axis, loaded from a JSON request and saved in sessions. [docs: docs/timeline-intervals.md]
- Timelines: rows with colour levels have a Colour levels button to edit, add, remove and reset ranges and colours. IMAP solar wind speed rows start with slow, intermediate and fast levels; their edges at 400 and 600 km/s are a rule-of-thumb estimate, not an instrument fact. [docs: none]
- Timelines: Managers > Timeline Manager loads the built-in timeline presets, and saves, loads, renames and deletes your own. [docs: docs/actions.md]
- Timelines: an Export toggle gives the timelines pane and its header the canvas's black or white background. [docs: none]
- Dropping one or more .cdf files on the window opens them as timeline layers and selects the time range that covers them all. [docs: none]
- 3D buoys: a ring marks the spacecraft behind each timeline row, and nearby spacecraft share one. Hovering a buoy shades its rows and hovering a row lights its buoy. A row's options pick the spacecraft, show its 3D model where one is listed, and set the shared buoy switches (show, names, halo, trails). [docs: none]
- IMAP: its position comes from JPL Horizons, so its timeline rows get a buoy. Show model offers to download the Johns Hopkins APL model from its address and asks first; the model is not bundled. [docs: docs/data-sources.md]
- Comets: Orbit width and Marker size sliders, saved in sessions. [docs: none]
- 3D view: an Earth switch among the Planets controls hides Earth's dot and name; the viewpoint marker can be hidden, a dot, a camera or an eye, in a colour you choose, set in the Viewpoint palette. [docs: none]

### Changes
- Presentation on one screen keeps the timelines pane under the picture; Presentation > Timelines turns that off. [docs: none]
- Timelines: the layer list shows every row, and the overview strip pans when dragged sideways and zooms when dragged up or down or scrolled. [docs: none]
- Identify: each ring is drawn at its layer's place in the stack, so an opaque layer above it hides it. [docs: none]

### Fixes
- A long request with many refused pieces shows one error report instead of one window for each piece, and an identical message already on screen or waiting is not repeated (issue 298). [docs: none]
- The readout near the top left of the canvas is no longer cut off. [docs: none]
- Planet and Earth names face the screen in rotated 3D views. [docs: none]
- Overlay, camera and scene lists no longer cut names short to make room for an empty Time column. [docs: none]

### New (prepared as 0.9.3, not released)
- Opening an export record (.hfrec) on a computer where its local files are not at the recorded paths now finds them in the FITS library by their SHA-256 and replays from the library's copies; the notes in the replay window say how many were found. [docs: release/RELEASING.md]
- The 3D Scene pane gains a switch for all 3D layers at once, an Add layer menu (comet, 3D model, point cloud), and the planet controls, moved there from the grid layer. Each spacecraft model has its own Track (orbit line, span in days) and Field of view toggles, like the comets. [docs: docs/comets.md]
- Fields of view in the flat projections are now painted on the plane of sky (the FOV layer's Fill switch), and in 3D each cone's far end follows the sphere about its spacecraft instead of flat chords (the Curved switch). Spacecraft models face the Sun by default, with a choice of which file axis does and a roll; this is a model of the pointing, not telemetry. [docs: docs/ddf3.md]
- Comets in 3D: each comet gets a heliocentric ephemeris, rings drawn where each image's spacecraft saw it, and its orbit and now-dot in every 3D mode; Identify names a comet's rings and dot, linked per comet. [docs: docs/comets.md]
- Footer readout: shows zoom, warp and crop always, and what a held canvas key edits; the name sits at the end in a fixed slot, the readout blanks after 3 s idle, and / resets zoom, warp and crop. [docs: docs/actions.md]
- Canvas keys: T turns Render in 3D on or off and 1 to 5 pick the projections in the palette's order; Option+W A S D pan the view with no mouse; M switches the toolbar tool between Rotate and Pan, and W A S D then follow the tool (in Pan they pan and Option flips them to rotation); a toast says why warp and crop keys do nothing in a view that does not use them. [docs: docs/actions.md]
- Image Layers: a layer's options have foldable sub-sections. [docs: docs/actions.md]
- Identify: a second-line toggle, Boldness sliders (they work live), and a comet glyph (the ring plus a tail) that scales with exports. [docs: docs/identify.md]
- The PUNCH dialog offers version v0m in the version picker. [docs: none]
- Install with Homebrew: `brew tap GillySpace27/tap`, then `brew install hfstudio`. A Homebrew install shows no update dialog; brew owns updates. Builds before 0.9.4 look for the old cask name (heliofits-studio) when they check for updates. [docs: README.md]
- Canvas keys: [ and ] zoom in and out while held, comma and period make the warp weaker and stronger, and apostrophe and semicolon tighten and loosen the crop, all at half the turn rate and faster or slower with Shift or Option; F and V are free again. Warp and crop act where the projection has a Warp or Crop slider, take the knob back from CME tracking as the sliders do, and the sliders follow. A zoom key a Keybindings OK had stored on Up or Down is reset once. [docs: manual/views.md]
- On the canvas, Shift held makes the camera keys (W A S D Q E and the zoom keys) five times faster, as Option makes them five times slower; both together cancel. Shift with a drag, or with N, P or Delete, still annotates. Both modifiers are listed in Help > Keyboard Shortcuts and in Settings > Keybindings > Canvas keys. [docs: manual/views.md]
- On the canvas, I and O trim the movie's start and end to the frame shown, as they do on the time slider, and Home and End go to the first and last frame of the movie. View > Turn Tracking On or Off, Turn Differential Rotation On or Off, Show or Hide Corona and Turn Multiview On or Off do what the toolbar buttons do, so they can be found with Cmd+K and given a key in Settings > Keybindings. [docs: manual/views.md]
- Canvas keys: G shows or hides the grid, the same switch as the Grid row's checkbox; View > Show or Hide Grid does the same and can take a key of your choosing. A canvas key you had already moved onto G stays yours, and the new command starts unbound. While recording, G and R are ignored unless Record live changes is on, as the held keys already were. New default keys: Cmd+Shift+C Copy Frame, Cmd+D Duplicate Layer, Cmd+F Find Body, Cmd+I Identify Under Cursor, Cmd+E Quick Share, Cmd+L PUNCH Latest (Ctrl off a Mac). Help > Keyboard Shortcuts now also lists the keys that cannot be changed (Space, the arrows, J K L, I and O, X Y Z, N and P, Esc). A canvas key can no longer be moved onto J, K or L, and off a Mac Alt with a canvas key no longer opens a menu. [docs: manual/views.md]
- Help > Open Demo Scene looks better: the coronagraph frames share one colour table, RHEF is on the LASCO frames, the LASCO frames are turned to exact north-up so they no longer moire, and the PUNCH mosaic is four times as sharp (the samples grow from 1.6 to 2.2 MB). [docs: Help menu]
- Theme Manager > Visibility has a "Drop shadow under each section" option (off until ticked), and Copy as built-in puts a theme on the clipboard as an entry for resources/themes/bundled.json, which the program loads with the built-in themes. [docs: manual/filters-and-colour.md]

### Changes (prepared as 0.9.3, not released)
- The comet list's Show in scene button is now a Show in 3D scene toggle: switching it off turns the comet layer off and keeps it, with its settings. [docs: docs/comets.md]
- HelioFITS Core moves to pyHelioFITS 10892f0 (from 864b2362): looking files up by hash (`record.locate`), a verdict for every frame of a movie, the Windows socket fix, and a golden set of four records. A release now runs that golden set against the pinned Core (`release/replay.sh`) and stops if a pixel digest drifts. [docs: release/RELEASING.md]
- Session open: a session opens at its own framing, and the PUNCH and MLSO dialogs adopt the master time. [docs: none]
- Send Feedback needs a name, an email or a GitHub handle, so a report can be answered; a report sent from an error dialog may leave it empty. [docs: none]
- The activity sampler runs at 1 Hz when idle (10 Hz while busy). [docs: none]
- Studio polish: the filter row, planet style, sidebar glyphs and layer selection. [docs: none]
- Identify: Highlight All is quiet until the pointer comes near. Every mark is one thin, dim line on a small ring (no halo, no pulse, no label; planet symbols at 70 percent size) until you reach it or click it, when it gets the full glow, the pulse and the name; turning Glow off no longer turns the whole page of marks loud. The answer under a still pointer now follows the view (zoom, warp, crop, orbit, playback) instead of waiting for the pointer to move. The Identify panel is grouped under subheadings (Under the pointer, What to name, How it looks, Advanced), with the observers behind a disclosure and a line saying whether Identify works in the current projection; all settings and the two planet-marker boxes are kept. A spinner saves once it rests instead of at every tick, and Reset is one write instead of sixteen. [docs: docs/identify.md]

### Fixes (prepared as 0.9.3, not released)
- Annotations drawn off the solar disk now appear in the plane of the sky; a one-time hint explains Shift. [docs: none]
- CCOR2 images: null pixels (NO_DITHER float images) decode as NaN instead of a value. [docs: none]
- Regression fixes: the scroll wheel, 3D image stacking, frame rate, the Identify crop and the Earth button. Track lists pass the wheel up to the sidebar. [docs: none]
- The planet controls in the 3D Scene pane follow the grid layer that a session load swaps in; comet Position Angle is measured at the Sun, not at the comet. [docs: docs/comets.md]
- Linux package: the bundled Core console scripts (hfcore, heliofits-mcp) run from any folder. [docs: README.md]
- Stars sit on their own pixels: in Orthographic and Helioradial in 3D the Stars overlay was placed with the wrong formula off the Sun line (35 arcsec at 4 degrees in both angles, about 100 arcsec at 5.6 degrees, more further out) and, in 3D Helioradial, on the plane of sky instead of the surface the corona is drawn on. They are now placed where the imagery shows the same direction, in the frame of the active image layer, Helioradial (flat) draws them too, and orbiting the camera no longer turns them away from the imagery; the star under the pointer and its Highlight All ring follow. [docs: docs/starfield.md]
- The download review window lists each ticked event group as a row (assumed 15 events a day over the session's range, labelled as assumed), with the same Download, Postpone and Cancel choices. A long range can now trip the guard on events alone. Postponed groups stay ticked but request nothing until you tick them again; Cancel unticks them.

## HelioFITS Studio 0.9.2 (pre-release, 2026-11-12)

### Changes
- The Image Layers and Playback and Recording sections start open on a fresh install; a fold state already saved in your settings is kept. [docs: docs/actions.md]
- On a Mac the sidebar section keys are swapped to read more naturally: Option+1 to Option+9 now fold the left sidebar's sections and Shift+Option+1 to Shift+Option+9 the right one's (Option+0 and Shift+Option+0 collapse all, left first and right first). Keys you changed in Keybindings are left as you set them; only keys still at their default move. Off a Mac nothing changes. [docs: docs/actions.md]
### New
- Help > Keyboard Shortcuts (Cmd+/, Ctrl+/ off a Mac; the same key closes it, as does Esc) opens a searchable overlay of every keyboard shortcut in force, grouped by area, with key caps spelled for your platform. It reads your current keybindings, so a change in Settings > Keybindings shows at once. The Welcome window has a Keybindings button for it. [docs: Help menu]

- Help > Open Demo Scene now loads six frames of one moment, 2025-08-14 about 09:00 UTC, bundled with the program and shrunk by block median: SDO/AIA 171 and 193, Proba-3/ASPIICS, SOHO/LASCO C2 and C3, and the PUNCH average mosaic. They line up on the Sun, work offline, and add 1.7 MB to the download. The Getting Started tour still loads its single AIA sample. [docs: Help menu]

- Settings > General > Local API now has three levels for what a script or assistant may do without asking: allow everything, ask before removing from the scene (the default, as before, now also before it overwrites an export or a saved session), or ask before every change. After the question has come up three times in two minutes, its dialog offers to approve that caller's commands for a number of minutes you choose; whole-scene discards (new or opened session, quit, revert, close) are still asked every time, and each command it lets through is logged. [docs: docs/local-api.md]

### Fixes
- The Welcome window is a launcher instead of a page of help text. One large button does the likely thing: the Getting Started tour the first time, then Continue when something is open, the last session when the canvas is empty, or Open Session. Start Blank, Open Session and Open Demo sit under it, recent sessions under those, then four help buttons (Search Controls, Keyboard Shortcuts once that window exists, Tours, User Manual) and More help for Tip of the Day, Send Feedback and the MCP and Local API docs. What each one does is its tooltip and what a screen reader says, not a paragraph. The first window after an update highlights What's New. A release build shows its version alone, with the full build line on hover; other builds show the full line. The Close button is gone: Esc or the window's close button closes it. [docs: manual/first-steps.md]
- "Show this window at startup" is now "Show this window: Automatically, Always or Never". Automatically, the default, opens it the first time, after an update, and when Studio starts with nothing open, and skips it when a session is already open. A ticked box carries over as Always and an unticked one as Never. At startup it also stays away if you click or type in the main window before it appears, and it closes when you click the main window; opened from the Help menu it stays until you close it. Tip of the Day keeps its own switch. [docs: manual/first-steps.md]
- A saved session no longer grows a copy of the Dataset Coverage and Bodies in Field timeline tracks every time it is saved and reopened. Every copy repainted every frame bar, so a session reopened enough times (one held 5,791) kept the event thread at 100% and the window frozen with the beach ball. Opening such a session now collapses the copies to one.
- Tooltips stay up until you move the pointer off the control, instead of vanishing after about four seconds. A click, Esc, or switching to another window also hides one. The delay before a tooltip first appears is unchanged in spirit (0.6 s).
- The hint on an empty canvas now sits at the bottom, one line, and says what a drop does: "Drop any FITS, JPEG, JHV, or HFREC file to start or extend the session". The grid and the center are clear for a screenshot. The "Java option missing" dialog now says Studio, not HelioFITS Studio.
- About and the Welcome window now say which build you are running: the version with its commits since the tag (0.9.2+37, once the tag exists), the build number (the commit count), the commit, and "debug" for a debug build, plus a line "built Nov 10, 2026 11:09 MST (2 minutes ago)" ("released ..." in a release build). Before, an untagged version read "version 0.9.2, build 0.9.2". The jar carries `jhv.built` and `jhv.channel`; a plain `ant jar` and CI leave the channel empty. [docs: release/RELEASING.md]
- The download review window has Download all, Postpone all and Cancel all buttons, and a Cancel choice on each layer that leaves it out of the session. A Cancel button beside Go loads nothing and returns to the Welcome window with a blank session; the session being opened is not written to, and the Untitled one it replaces is kept in Open Recent.
- Studio now opens blank unless you chose "Reopen the last session" in the Welcome window or Settings. The Welcome window has a Reopen Last Session button.
- The Task Manager's Right now list keeps finished work instead of dropping it the moment it ends: each line has a Status (running, success, failed, cancelled; stopped for a recording you stopped), stays until you press Dismiss, and Clear finished empties them all.
- In the Task Manager, the Recording row no longer deselects itself every half second, and Stop now stops the recording (the frames so far become the movie). The Right now list was keeping its selection by layer, which a recording does not have.
- The Windows and Linux packages now carry HelioFITS Core, the FITS library engine, as the Mac app already did, so Use FITS and the FITS library work there without installing anything. It is the same pinned core, in its own Python inside the package, and on Windows its files are signed with the rest of Studio. [docs: docs/storage-folders.md]
- Scrolling the left sidebar with the pointer over the image layer list no longer stalls: the list was keeping the wheel events for itself although it never has anything of its own to scroll.
- Settings > Theme > Visibility has a Scroll bar width slider, from the usual thin bar up to 30 pixels, for those who prefer to drag the bar. It applies to the left and right sidebars and to palettes, at once.
- The imagery no longer flickers as the pointer moves over it. The colour legend asked for a full redraw on every mouse move, wherever the pointer was; it now redraws only while the pointer is on the legend or its tooltip is up. With Stars on, a redraw at a viewpoint whose stars were not yet built also dropped every star for a frame; the previous stars now stay until the new ones are ready. [docs: docs/starfield.md]

### Big loads and a window that stops answering
- Load Whole Dataset has a third answer, **Stream (memory-mapped)**, beside Load all and Cancel. Each frame of a streamed layer is decoded once, written under `Cache/stream/` as raw half floats and mapped from there; a bounded window of mapped frames stays in memory. The memory and disk budgets and the remembered choice are Settings. Plain frames only; anything else uses the ordinary cache. [docs: docs/streaming.md]
- The review dialog for a large load shows one choice per layer, Postpone or Download / load from disk. A layer starts on Postpone when it alone is over the frame or size limit, and on load otherwise. One Go button, with a live total of what will download. Closing the window postpones everything that would download. [docs: docs/load-guard-scope.md]
- A watchdog notices when the window stops answering: after 10 s of silence new downloads are held and the event thread's stack is written to the log, and after 30 s all loads are cancelled. The local API has `POST /stop` (with the token), which does the same cancel on its own thread, so it works when the window does not. [docs: docs/local-api.md]
- The stall dialog is one non-modal window that never takes focus (before, each new stall opened another modal dialog on top: 19 deep overnight in one run), and later stalls update its text. A stall that cancelled nothing resumes downloads by itself once the window has answered for 30 s; a person is asked only after a cancel, a `/stop`, or three stalls within five minutes. Keep on hold has a way back: Resume in the Task Manager, and in the footer NET light's popover ("Downloads on hold"). [docs: docs/load-guard-scope.md]
- Stop in the Task Manager and in the footer now stops the layer: it cancels the layer's load and stops a JPIP stream's read-ahead (frames already here stay). It cancelled only a save to file before. [docs: docs/load-guard-scope.md]
- The layer panel's cache readout no longer runs on the event thread: it read the FITS library's configuration and opened its index for every frame not in the cache, which was inside 19 of the 33 stalls logged on 2026-11-09. It runs on a background thread, at most one at a time per panel, and shows the last answer. [docs: docs/load-guard-scope.md]

### Replayable exports
- The Record panel has a Bundle source data with export checkbox (off unless chosen). When on, each still or movie also writes `<export file name>.data.zip` beside it: the local files the scene reads, in the format File > Export Session with Data writes, so the same reader opens it. A still packs only the files of the frame it shows plus the frames those depend on (the previous frame for a running difference, the first for a base difference, every frame for a sequence filter); a movie packs the layers' files. The panel shows the files and size it would pack now. Archive layers download again on the other computer; Helioviewer layers have no file. The commands exportStill and exportMovie take `bundle_data`. [docs: manual/sharing.md]
- Every export record now says what is needed to check a replay. The sidecar (hfrecord 1.1) gains an environment block (operating system, Java, GPU strings, dither setting, bundled HelioFITS Core commit, and for a movie the ffmpeg version; no host or user name), a SHA-256 of the exported pixels as they went to the encoder (and one per frame for a movie or frame series), a hash of a PNG still without its text chunks, a frame map saying which source file each layer showed in each movie frame, and a reproducibility verdict with the reasons an exact replay is not possible (a Helioviewer layer, a development build, a downloaded star catalogue, an unidentified source file). It claims nothing about another GPU. [docs: docs/spec/README.md]
- An export's `.hfrec` opens on its own: drop it on Studio, open it from the desktop, or use Open in New Window in File > Open Export Record. The scene it carries loads in a new window (never over the one you are working in), a movie as its first output frame only (and what a difference needs) unless you choose Load whole range, local files found again in the `.data.zip` named in the record when its SHA-256 matches. The new window draws the picture again at the recorded size and says Identical (the pixel digests agree), Equivalent (the digests differ but the pictures agree within a tolerance you set with -Djhv.replayTolerance, none by default), Different, or Cannot check (for example a different size). Save Scene as .jhv... in the same dialog writes the record's scene as a session file. New command sessionLoad loads a .jhv, a .data.zip or a .hfrec, from a script, the command line or the MCP server. [docs: manual/sharing.md]

### Chained filters
- A layer can chain up to three filters in series. Below the Filter row in the Filters palette (and in the layer's Intensity options) **+ Add another filter in series** adds a step with a filter and a Weight; each step mixes its result with the one before as `(1 - weight) * previous + weight * filtered`, so "MGN at 60% on RHEF" is `0.4 * RHEF(x) + 0.6 * MGN(RHEF(x))`. A swap button exchanges a step with the one before it (the weight stays with its position), a remove button drops it, and a line of words reads the chain back. The Υ button is live whenever RHEF is in the chain, and the display blends the response factor and Υ toward their RHEF values by the RHEF share of the result. Sessions write `filterChain` beside `filter` (an older Studio opens the first filter only). The export record writes one image_filter step per stage with its weight and index, plus the blend formula and the precision settings (-Djhv.filterChain.maxStages, -Djhv.filterChain.rhefInput), so the chain can be redone. The command filterSet takes `chain` and layerList reports it. Each weight change re-decodes the layer; the weight applies when the slider is released. [docs: manual/filters-and-colour.md]

### Identify panel
- The cursor identifier's settings are now a panel in the right sidebar (the toolbar's More menu has its button, and Settings > Identify has an Open the Identify panel button), so a setting can be changed while watching its effect. Above the settings it shows what the identifier matched under the pointer and why: for each body the layer, the separation against the allowed radius (angular radius plus pointer tolerance), distance, angle from the Sun and any qualifier, and the observer and time each visible image layer used. The last answer stays after the pointer leaves the image, Freeze this result holds it, Copy puts it on the clipboard as text for a bug report, and Reset restores the numbers and finer switches. [docs: docs/identify.md]
- With Identify on, the body named under the pointer glows softly along its own outline (its limb as the current view draws it, not a circle), and a short pulse runs outward when the pointer reaches a different body. Both are switches in the Identify panel (Glow around what is identified, Pulse when it changes), on by default, and identifySet takes `glow` and `pulse`. The Sun, models, orbit markers, events and stars are not outlined. Never recorded or exported. [docs: docs/identify.md]
- Identify glow is steady and round again for planets in HPC, Observer Sky, Helioradial and Helioradial Unrolled: the outline of a body under a pixel was solved through a probe that snaps to whole pixels and then enlarged, which drew ragged squares that flickered as the pointer moved. [docs: docs/identify.md]
- Clicking the highlighted object selects it, and it stays selected as it moves: the glow, the name beside the pointer, the footer and the panel readout follow the object as time or the view changes, instead of staying where you clicked. Click it again, or click empty space, to deselect; clicking another highlighted object selects that one. Shift-click leaves the click to other tools. The name beside the pointer is now written in the colour of the icon it describes (Colour the name like its icon, on). New: Planet symbols instead of rings, and Always show planet symbols (☿ ♀ ♁ ☽ ♂ ♃ ♄ ♅ ♆ ♇), both off by default; identifySet takes `tooltip_by_kind`, `symbols_instead` and `symbols_always`. [docs: docs/identify.md]
- Identify glow now fires in Helioradial and Helioradial Unrolled (it was found by solving the page backwards from its middle, which never converged there for small bodies such as planets). The Identify on/off box moved to the top of the panel. An object's name in the readout is bold and coloured by kind (stars white, planets green, the Moon silver, the Sun amber, comets red, CMEs orange, clusters teal, galaxies violet, diffuse nebulae blue), and the icon takes the same colours, or one colour you choose (Icon). Highlight all named objects in view puts the icon on every named body, named star and dataset object at once; the hover pulse still plays. New optional datasets: comets in the movie's field, CMEs (CACTus), open and globular clusters, galaxies and nebulae (OpenNGC, fetched on first use). identifySet takes the new switches. [docs: docs/identify.md]
- Sidebar section titles now carry the side with their number (L1, L2 on the left, R1, R2 on the right), as in View > Left/Right Sidebar Panels. [docs: docs/tips-and-tooltips.md]

### Global preferences
- File > Save Global Preferences and Load Global Preferences (and buttons in Settings > General) move your configuration to another computer or through a reinstall: one readable, versioned JSON file with settings, keybindings, Canvas keys, interface scale, panel layout, Identify and the load guard limits. Passwords, the API key and window positions are never saved; folder paths only if you tick Include folder paths. A load shows what would change and asks first, ignores keys it does not know, refuses a value that fails its check, and deletes nothing. Studio also keeps a dated copy in Backups when it quits. [docs: manual/settings.md]

### Keyboard
- Canvas keys: R resets the view; Up and Down now zoom in and out while held, at half the speed of the W A S D Q E turns (Option held: slower), in place of the slow Cmd+= and Cmd+-, which stay in the View menu; the playback rate moves to Cmd+Right (faster) and Cmd+Left (slower), Ctrl off a Mac, with the readout kept. Plain Left and Right still step a frame, and Cmd+Option+Left and Right stay Step Frame. All eleven are rebindable under Settings > Keybindings > Canvas keys.... [docs: manual/views.md]
- In presentation mode the pointer is a large white arrow with a heavy black outline, bright on the black sky and still visible on a white frame, on the main canvas and on the projector's window (it was the system's small arrow, hidden on the projector). Java's habit of hiding the pointer in full screen is switched off too. [docs: manual/views.md]
- System keys are never taken: Cmd+Tab, Cmd+Shift+Tab, Cmd+Q, Cmd+H, Cmd+M, Cmd+Space and Cmd+` are passed over by Studio's key router whatever a command is bound to, and Cmd+Tab reaching Studio is written to the log, so the log shows whether the system handed it over. [docs: manual/views.md]
- A key that reaches a section, layout or Collapse All command by both routes (Studio's key router and the system menu bar) now runs it once: a second call of the same command within 120 ms is dropped, so Collapse All counts one press, not two, and a section key does not toggle twice. Each Collapse All press is written to the log. [docs: docs/actions.md]
- On a Mac the sidebar-section and layout keys (Cmd+[, Cmd+], Cmd+\, Cmd+Shift+= - 0, and the section numbers) now reach their commands even where the system menu bar named the key differently (Cmd+Shift+= arrives as "+"), and the section keys are matched by key code, so Option+digit works although it types a symbol; the left side uses Shift+Option so Mission Control's Ctrl+digit cannot take it. Holding Shift+Option or Option alone boxes that side's numbers (see below). [docs: docs/actions.md]
- Sidebar sections fold from the keyboard with two keys, one modifier per side: Ctrl+1 to Ctrl+9 for the left sidebar's L1 to L9, Alt+1 to Alt+9 for the right one's R1 to R9 (on a Mac, Option+N for the right and Shift+Option+N for the left, because bare Ctrl+digit is the system's switch-to-desktop), replacing Cmd+N and Cmd+Option+N. Option+0 (Alt+0) collapses everything in three presses within 5 seconds of one another: the first folds every section of the right sidebar, the second the left one's too, the third collapses both sidebars and the timeline strip; Shift+Option+0 is the same with the left sidebar first. It never unfolds anything, and a pause of more than 5 seconds starts over. Holding Option (or Shift+Option) for a moment puts that side's key numbers in a box in the theme's accent colour, pushed light or dark until the number reads at 4.5:1 and the box stands out from the header at 3:1, with the headers themselves staying put (Settings > Theme > Visibility can turn this off). Off a Mac, Ctrl+9 and Ctrl+0 stay Zoom to Fit and Actual Size, so the left side has eight keys and its collapse-all is in the View menu. [docs: docs/actions.md]
- Cmd+[ and Cmd+] show or hide the left and right sidebars and Cmd+\ the timeline. Cmd+Shift+= and Cmd+Shift+- scale the whole interface and Cmd+Shift+0 puts it back to 100%, at once, with no restart (View > Interface Scale, and the Interface scale menu in Display Scaling). Cmd+= and Cmd+- stay the picture's zoom. Every key can be changed in Settings > Keybindings. [docs: docs/actions.md]
- With the pointer over the picture, W and S pitch, A and D yaw and Q and E roll the scene while held (Option held: slow), with the playback rate on keys of their own. A key moves the near side of the scene the way a drag that way would; a hold is one undo step. They aim the look direction in Observer Sky and do nothing in the flat projections. All the keys are rebindable under Settings > Keybindings > Canvas keys..., which also has Invert pitch and yaw and the turn rate. While recording they are ignored unless Record live changes is ticked in the Record panel. [docs: manual/views.md]

### Seeing what Studio is doing
- While a script or assistant drives Studio (the local API, or SAMP), the window's edge glows and the footer says who: "Driven by Claude Desktop via heliofits-mcp: layerAdd, 12 s". The colour says who: orange for an assistant through heliofits-mcp, blue for a Python script, green for any other program, each a token in the Theme Manager. The glow holds for 5 seconds (a Setting) after the last command answers and fades out; it is drawn around the window's content, never over the image, so exports are unaffected. Settings > General > Local API turns it off.
- A row of five footer lights, like the lights on a mixer or an old disk drive: CMD (a command arrived from outside, in the driver's colour), CPU (decoding or computing), DISK (bytes read or written, from the operating system's per-process counters, switchable), NET (bytes over the network) and MEM. MEM is an outline when memory is healthy, solid amber when it is tight and blinking red when it is short; it judges the Java heap after collection and the time spent collecting, not the size of the frame cache, and its tooltip says what is short and what to do. Click any light, or the driver chip, and a panel opens with what that light owns and how to stop or manage it: Stop on a layer download, a movie recording or an export job; Task Manager for compute and network; Cache Manager and the exports folder for disk; Free up memory and Memory settings for MEM. Its Show log button opens the Activity window (also Managers > Activity...): a live record, filterable by light, of every command with its answer and time, each download, file read and export, HelioFITS Core's output as it runs, memory changes and the log. [docs: docs/local-api.md]
- New commands activityLog (read what Studio did, after a sequence number; the same record the window shows) and activityShow. pyheliofits and heliofits-mcp name themselves in a new optional X-HFS-Client header; protocol hfstudio-api/1 is unchanged. [docs: docs/local-api.md]

### Identify under cursor
- View > Identify Under Cursor names the Sun, the Moon or a planet under the pointer in the footer, as each image layer's own observer saw it at that frame's time, so the Moon in a PUNCH mosaic or a planet in LASCO C3 is named where it is drawn. It works in Orthographic, HPC, Observer Sky, Helioradial and Helioradial Unrolled. A body that is off the imagery says why (behind the Sun, behind the occulter, outside the field). View > Identify Tooltip adds the name, distance and angle from the Sun beside the pointer when it rests. Settings > Identify has the tolerances. [docs: docs/identify.md]
- New commands identifyAt, identifyLocate, identifyInField and identifySet. identifyInField says when each body is in a field of view over a date range, by day, from the ephemeris: a quick way to find a date without the Moon in PUNCH. [docs: docs/identify.md]
- The date picker's calendar can mark the bodies in the PUNCH field (or the active layer's) under each day and grey out days with the Moon, or with any body, so a Moon-free date is a glance. A Bodies in Field timeline track draws the same as one lane per body. [docs: docs/identify.md]
- In the 3D (Orthographic) view the identifier names spacecraft model layers and the orbit plot's markers under the pointer. With the camera turned away from an image layer's line of sight it names only what is drawn: bodies on the imagery and the models, not bodies hidden or off the field. The orbit plot's hover label now sits beside the pointer when the view is inset. [docs: docs/identify.md]
- The identifier also names SWEK events under the pointer ("AR 13664"), the comet the Track comet panel follows, and the FOV outlines the pointer is inside. Alt-click pins a body's label to the view, where it follows the body and is saved with the session; View > Find Body... pins a body and says where it is. New command identifyPin. [docs: docs/identify.md]
- View > Identify Stars names the star under the pointer from the Hipparcos catalogue: its IAU name ("Alpheratz"), Bayer designation or Hipparcos number, as Settings > Identify chooses, down to the faintest magnitude set there. Names come from the IAU Catalog of Star Names, downloaded once and cached. [docs: docs/identify.md]

### Starfield
- A Stars row under Overlays (off by default) draws the background stars and, optionally, the planets in the observer's view, at their true directions for that observer and time: real stars line up with the stars in a LASCO C3 frame. Stars come from the Hipparcos catalogue down to V = 9, downloaded from ESA the first time the row is ticked (about 4.5 MB, kept in ~/HFStudio/Catalogs) and never shipped with Studio. Options: the faintest magnitude shown (default 6), star colours from B-V with a saturation slider, point size, Mercury to Neptune (not the observer's own planet), the Moon, and drawing over the imagery instead of under it. Sessions keep the settings. Shown in the 3D views from the observer for now; Observer Sky and the orbited camera come later. [docs: docs/starfield.md]
- Stars and planets also show in HPC and Observer Sky, placed through the same mapping as the imagery, so they follow zoom, the sky projection and where the view is aimed. Observer Sky shows the whole sky, not only the 80 degrees about the Sun the 3D views keep. [docs: docs/starfield.md]

### Storage folders
- Settings > Storage lets you choose where the exports and the download cache are kept, for example on an external drive, and shows how much each uses. Move existing files carries what is already there across, keeping every export beside its .hfrec record and never overwriting a file. If a chosen drive is not connected, Studio uses the default folder for that session and says so, and a link at the default place that points at a missing drive no longer stops Studio from starting. [docs: docs/storage-folders.md]

### Helioradial 3D
- In Helioradial with Render in 3D, each image layer now stands as its own observer saw it, as in Orthographic: a Solar Orbiter or STEREO frame is tilted against an Earth-view frame by the angle between the spacecraft, so the instruments' offsets show when the view is turned. The Projection palette's Each image at its observer turns it off, which faces every layer to the viewpoint as before. On for a new session; a session saved before opens with it off, as it was drawn. [docs: manual/views.md]

### One store for FITS downloads
- When there is a FITS library, a FITS file Studio downloads now moves into the library instead of being kept twice (once in Studio's cache, once in the library). Studio finds it there again by its download address, with or without HelioFITS Core running, and an existing cache moves into the library once, in the background, so its space comes back. Without a library, or with a HelioFITS Core older than this release, nothing changes: downloads stay in Studio's cache as before. [docs: docs/storage-folders.md]
- Settings > FITS Library has Choose Folder..., which puts the FITS library in another folder or on another drive: an empty or new folder becomes a new library, a folder that already holds one is used as it is, and HelioFITS Core's warnings about the place (a sync service folder, a network drive) are shown. The library used before stays where it is, with its files. [docs: docs/storage-folders.md]
- The FITS Library tab now says plainly which case applies, with the action that fixes it: the library is on, its drive is not connected, there is none yet (Choose Folder... makes one), or this computer has no HelioFITS Core (Studio works without one, and the tab says where to get it). It replaces "None found: install the HelioFITS Cache Manager, or set HFCORE_CORE". [docs: docs/storage-folders.md]
- On macOS, the first FITS download on a computer with no library makes one at ~/HelioFITSLibrary and says so once. It never happens where HelioFITS Core already has settings, so a library on a drive that is not connected is never replaced. [docs: docs/storage-folders.md]
- Studio for macOS now carries HelioFITS Core at pyHelioFITS 864b236 (was be1e7a1). The first core that can take a download over (consume) and find a file by its download address, which the one store above needs, is a8c769f; 864b236 is that core plus the smaller bundled Python and the `pyheliofits` package rename. [docs: release/fits-core.txt]

### Easier to find panels
- The sidebars' top-level sections are easier to tell apart, and it is on by default. Managers > Theme Manager has a Visibility section with an Easier to find panels checkbox and four options under it: stronger section headers (a stronger band where the title can still be read on it, a thicker rule and more space under each section), an accent stripe on the leading edge of each header, section numbers (1, 2, 3 in the order the sections appear, only where there are two or more), and a highlight on the header under the pointer. Each applies at once and is remembered in the settings, so it follows whichever theme is chosen. Turning the checkbox off restores the previous look exactly. [docs: manual/filters-and-colour.md]
- The theme editor has a new colour, Section header text (strong), for the section titles when Stronger section headers is on. It starts as a muted complement of the theme's accent, so it is clearly a different hue; it is held to 3.5:1 on its band (the plain title keeps 4.5:1), so the hue stays visible on the built-in themes. Click its swatch to choose any colour.

## HelioFITS Studio 0.9.1 (pre-release, 2026-11-04)

### 3D model layers
- A model layer (Layers > Open Model Layer) has options: place it at Sun centre as before, or at the real position of a planet or spacecraft at the frame's time. Placed models are drawn at true size, with Units for files that are not in metres, an Enlarge slider up to 10^10x and a minimum on-screen size so a spacecraft stays visible at its real distance; a status line says how much larger than true size it is drawn. Positions come from the bundled SPICE kernels, or the ROB position service for Parker Solar Probe, SOHO, SDO, STEREO Behind, BepiColombo and PROBA-2. Models with heliocentric metadata are unchanged. Sessions keep the placement. [docs: docs/data-sources.md]
- Managers > 3D Model Manager lists eleven spacecraft models from NASA 3D Resources (SOHO, SDO, STEREO, Parker Solar Probe, Hinode, Ulysses, MESSENGER, RHESSI, Wind, ACE, DSCOVR). They ship inside Studio (9 MB), each checked against the SHA-256 its list entry pins, so they work offline. Import File and Import from URL add your own .glb or .gltf models beside them. A model shows in a preview in the window that can be turned with the mouse before Add as Layer puts it at its spacecraft's real position, at the size its list entry gives with the page it came from (SOHO, SDO and STEREO; the others say their size was not checked). Models with WebP textures and PNG fallbacks (Parker Solar Probe, Ulysses, MESSENGER) now load. [docs: docs/data-sources.md]
- A model layer can now be placed at ACE, Wind and DSCOVR (positions from HelioFleet's JPL Horizons extracts, from 2010) and at Ulysses and MESSENGER (from JPL Horizons), as well as the planets and the spacecraft Studio already tracked. Hinode and RHESSI are drawn at Earth, which is exact to well under a pixel at heliospheric scale. Outside a source's dates the model is not drawn and the layer says why. [docs: docs/data-sources.md]
- An image layer's panel has two new buttons. Spacecraft adds the 3D model of the observatory that took the layer (SDO, SOHO, STEREO Ahead or Behind, Parker Solar Probe, or any listed or imported model named after it) at its real position, and removes it on a second press. Outside switches the camera to look down from solar north on the Sun and that layer's observer, framed to hold it with the observer below the Sun, so the model and the image are seen in place; a second press puts the camera back. [docs: manual/views.md]
- A new 3D Scene section in the left sidebar lists the things placed in 3D space, spacecraft models and point clouds, which used to sit among the overlays. Its Enlarge and Min size set the size of every model at once; each model's own Enlarge now multiplies the scene's, and its Min size is a multiple of the scene's (1 is the scene's). The scene's sizes are saved with the session, and Settings > General > 3D scene sets the sizes a new session starts with; a session saved before opens at 1x and 24 px, exactly as it was drawn. Models added from the list are named after their spacecraft (SDO) rather than the file's "Scene". Outside now turns the view so the observer really is below the Sun: it was off by up to a right angle whenever the camera had been turned before. [docs: manual/views.md]
- In a 3D view the FOV layer now draws each field of view as a translucent cone from its spacecraft, as HelioFleet does, with the instrument's name on screen at the far end, so a coronagraph's field and a heliospheric imager's offset to one side are seen in place. The FOV options have Cones and Labels; with Cones off, fields are outlines on the plane of the sky as before. New fields, from HelioFleet's instrument list and the MLSO instrument pages: STEREO Ahead HI-1 and HI-2 (toward Earth), Solar Orbiter SoloHI (east), Parker Solar Probe WISPR inner and outer (ahead along its orbit), SOHO LASCO C2 and C3, CCOR-1 (from 2024-06-25), PUNCH NFI and WFI (from 2025-03-12), and MLSO K-Cor and UCoMP. A field is not drawn before its instrument's first light. [docs: manual/views.md]
- The FOV layer now draws in the flat projections too, where it drew nothing before. In HPC, Observer Sky, Helioradial Unrolled and flat Helioradial, each field on is projected onto the current observer's sky with its name. Coverage draws the edge of the solar surface each spacecraft with a field on can see, in every flat projection, so in Latitudinal the overlap of several viewpoints shows on the map. Bodies marks the inner planets, Jupiter and each spacecraft with a field on, with an arrow and its elongation at the edge of the view for one off screen (in Latitudinal, the point below it). Controls that do nothing in the current projection (Cones in 2D, Coverage and Bodies in 3D, and the 3D Scene's Enlarge and Min size in 2D) stay visible but greyed, and their tooltips say where they apply. [docs: manual/views.md]

### Image Layers list
- The open drag hand now shows only on the body of an image row. Over the show checkbox, the drive radio and the remove x, which react to a plain click, the cursor is the ordinary arrow. Overlay rows keep the arrow.
- The hand closes while the mouse is pressed on a row and stays closed while the row is dragged; the faded copy of the row now travels beside the cursor instead of replacing it, where the system draws drag images. [docs: manual/first-steps.md]
- The show checkbox and the x have tooltips (the drive radio already had one), and the Getting started and Loading data tours now say what the radio does. [docs: manual/first-steps.md]

### Welcome window
- What's New is now a button in the Welcome window's header instead of the main panel, so the window shows the ways to start first. Take a Tour is a button that opens a list of every tour with its number of steps (Getting started marked as the place to begin); clicking one starts it. The first time the window opens, Return opens that list instead of Continue. A new Find your way around panel lists the help in the app: Search Controls with its keyboard shortcut, tooltips, Tip of the Day, the User Manual, the Help menu and Send Feedback. The footer has one Settings button (Display Scaling, the text size and interface scale, is under Appearance) in place of Settings and Display Settings, which is renamed Display Scaling since it handles only scaling. [docs: manual/first-steps.md]

### Managers menu
- All managers now live in a new Managers menu on every platform: Template, Study, Cache, Task, Toolbar, Theme and Keybindings Manager. The Window menu (macOS) returns to window management, and the managers no longer sit at the foot of File elsewhere. Find CMEs to Track and Find Comets to Track moved from Tools to Layers; Toolbar Manager moved from Tools to Managers. Command ids are unchanged; `themeManager` and `keybindingsManager` are new. [docs: docs/actions.md]

### Window menu managers
- The Window menu (the File menu off macOS) now holds Template Manager, Study Manager, Toolbar Manager, Cache Manager and Task Manager. Cache Manager replaces Load from Cache. Task Manager is the former Activity window under its new name, and its command id changes from `activity` to the Task Manager id. Two new tours show the managers. Study Manager's Save as template no longer keeps the source scene's export folder and overwrite policy, and the library's Delete button says why it is greyed out. [docs: docs/templates.md]

### Parameter study
- A Study window builds a set of movies or tiles by varying parameters of a scene. Jobs queue, run in the Task Manager, and a template can ask for its time range when it opens. [docs: none]

### Live Log
- The Live Log window has Wrap lines and Colors checkboxes, both remembered. Errors are bold red, warnings amber and debug lines grey. [docs: none]

### Display Scaling
- Display Settings is renamed Display Scaling (View > Display Scaling, its title and Settings > Appearance), since scaling is all it handles. [docs: manual/filters-and-colour.md]

### Export records
- Each export's processing record (`<file>.hfrec`) now opens with a readable report: who made the file and when, the output, the scene, and per layer the dataset, frames, time range, the first and last source file and every processing step with its values, then caveats and citations. The full source file list stays in the data below it. File > Open Export Record... shows the report for an export or its record, with Copy, Save as Text and Show every source file; Copy as Methods Paragraph, Copy as LaTeX and Save as Python Script use HelioFITS Core and are greyed out when it is not found. [docs: docs/spec/README.md]
- Processing records are now written as `<file>.hfrec` (for example `frame.png.hfrec`) instead of `<file>.hfrec.json`, with the same JSON inside, as HelioFITS Core now names them. Records under the older name are still read everywhere, `.hfrec` first when both are there, and File > Open Export Record accepts either. When Studio reads an older `.hfrec.json`, it renames it to `.hfrec` if no `.hfrec` is there and the folder is writable; otherwise it leaves the file as it is. Open Export Record says so in its status line ("Renamed to frame.png.hfrec"), and Settings > Layers has a Rename old .hfrec.json sidecars when opened checkbox, on by default, to turn this off. File > Migrate Sidecars in Folder... renames every older record in a folder and its subfolders at once: it counts them and asks first, renames only files that are records, never replaces a `.hfrec`, and reports what it renamed and skipped, as HelioFITS Core's `hfcore record migrate` does. [docs: docs/spec/README.md]
- Each `.hfrec` record now carries a small picture of its export under `preview`, the last entry in the file: the export itself for a picture, the middle frame for a movie or frame series, at most 320 pixels on the long side and 64 KB (PNG, or JPEG when a PNG would be larger). It is there so HelioFITS Peek's Quick Look and Finder thumbnails can show the picture even when the export is not beside the record. File > Open Export Record shows it at the top left beside the file name; for an older record without one it shows the PNG or JPEG export next to the record, and nothing for FITS, EXR or a movie. The copy of the record inside a PNG, EXR, movie or FITS file has no picture, and a layered EXR series gets none yet. [docs: docs/spec/README.md]
- Records written before there was a picture now gain one. When Studio renames an older `.hfrec.json` on read, and when File > Open Export Record opens a record without one, it adds the picture made from the export beside the record (the PNG or JPEG itself, the middle file of a PNG frame series, the middle frame of a movie) and writes it as the last entry, leaving every other character of the file as it was. A record whose export is not there, cannot be read, or is EXR or FITS is not rewritten. The Rename old .hfrec.json sidecars when opened setting turns this off too. File > Migrate Sidecars in Folder... is now Upgrade Sidecars in Folder...: it renames the older records and adds the picture to every record in the folder without one, and reports how many it renamed, how many pictures it added and how many it skipped. [docs: docs/spec/README.md]

### Loading and help
- Image files dropped together on the window load as one layer in name order, as a dropped folder and File > Open already do. [docs: manual/loading-data.md]
- Help > Open User Manual opens the field guide of the version you are running instead of the releases page. [docs: none]

### Fixes
- A parameter study no longer leaves one extra `HFStudio_<time>` folder in the export folder for every variant; each picture or movie is moved into the study's run folder. [docs: none]
- Helioradial and Helioradial Unrolled no longer draw the image black on Windows. The fix is checked on the Windows runner that tests every change; it has not yet been seen on a physical Windows computer. If your image is still black there, use Orthographic, HPC or Latitudinal and tell us. [docs: none]

## HelioFITS Studio 0.9.0 (pre-release, 2026-11-03)

### Command registry
- Every command now has one stable id, a plain description, a note of what it changes (read, write, destructive or interface only) and a JSON Schema for its arguments and result, and every one is run through one place that checks the arguments first. Help > Search Controls (Cmd-K), the guided tours and the Welcome window run commands that way. docs/commands.json lists them all in the shape of an MCP tools list, so an MCP server, an API or a command line can be added later without a second list of verbs. Help > Search Controls now shows each command's keyboard shortcut and, for a control, the tours that show it. Three commands take arguments (seekFrame, seekTime, rotateView90) and two read (listCommands, describeControl). [docs: docs/commands.md, manual/index.md]
- Eleven data commands, so a script can do a task rather than press a menu item: layerAdd (a Helioviewer or FITS library dataset over a time range, answered when its frames are loaded), layerList, layerRemove, layerReload (a FITS library layer asks the cache again, so a filled gap shows up), filterSet, viewSet and viewGet, frameGet (one frame's decoded values as an hf-decode-dump document, the form the sunpy parity test reads), previewRender, exportStill and exportMovie at a chosen size. Exports read the recording settings and never change them. [docs: docs/commands.md#data-commands]

### Local API
- Settings > General > Local API lets scripts and assistants on this computer drive Studio: the command registry over HTTP on 127.0.0.1 (JSON-RPC 2.0), at a port the system picks, with a key that is new each run in ~/HFStudio/api.json, readable by you alone. Off by default. The heliofits Python package and the heliofits-mcp server (Claude and other MCP clients) use it. A second switch, on by default, asks you in a dialog before a command that removes or discards something runs. [docs: docs/local-api.md]

### Keybindings
- Settings > Keybindings lists every command with its keybinding. Search by name, change a keybinding (Cmd or Ctrl, Alt, Shift and a key), remove it, or put it back to the default, one command or all at once. A keybinding that clashes with another command, with the system or with text editing (Cmd/Ctrl+C, X, A) is refused with the reason, and a keybinding must carry a modifier or be a function key so it cannot shadow J, K, L, I, O and the arrow keys. Changes apply at once, in the menus too, and are kept in the settings as `keys.<command id>`. The tip and tour texts that name a shortcut key are not rewritten when one is changed. [docs: manual/settings.md]

### Fixes
- Tile-compressed float images stored without dithering (the PUNCH L3 files among them) no longer read half a quantisation step too high. The FITS library Studio uses added that half step to every pixel, a bias of about 0.5% of the pixel on average and up to 50% on the faintest. Studio now takes it off, and agrees with astropy on the PUNCH files tested (the largest difference is 3.5e-18, float32 rounding). AIA, SUVI, ASPIICS and LASCO were not affected. [docs: release/RELEASING.md]

### Documentation
- HelioFITS Studio has a user manual, built with Sphinx in a light and a dark theme, and its revision history is generated from this changelog. [docs: manual/README.md]

### App icon
- The squircle window and the iris inside it are smaller (0.88 of their size), so a wider band of the violet ground shows around them, as on the RHEF icon on gilly.space [docs: none]

### Windows
- The Windows package is signed with Azure Artifact Signing. [docs: release/RELEASING.md]

### Releasing
- A release is published only with a decode-parity report for its own jar: Studio's decode of a fixed set of AIA, LASCO, PUNCH, ASPIICS and SUVI files is compared with sunpy and astropy, and the report is attached to the release. [docs: release/RELEASING.md]

## HelioFITS Studio 0.8.8 (pre-release, 2026-10-28)

### Sun pizza and templates
- Pizza, on the toolbar, cuts every shown image layer into its own wedges, squares or polar tiles of one Sun, so the same patch of the Sun is seen through every filter side by side. Nothing is resampled: each layer is drawn whole and keeps only its own cells. Wedges can be labelled with each channel's wavelength, the turn is animatable, and a spin can be recorded as a movie.
- Templates (Window > Templates... on macOS, File > Templates... elsewhere) open a saved scene on the latest, a relative or a fixed date range, as an Untitled session so the template is never written over. A built-in SDO sun pizza template comes with the app, and Refresh Data brings a template's FITS through HelioFITS Core.

### Memory and speed
- A long Helioviewer movie no longer fills the Java heap. The JPEG 2000 stream data of every frame used to be kept for good (27 GB for a 1291-frame layer), which left the program stopped in garbage collection most of the time. It is now one block per piece, counted against a memory budget, and the frames farthest from the one on screen are dropped when the budget is full; a dropped frame is read back from the disk cache when it is needed.
- Settings > Network > Memory sets how much of the computer's memory the stream data and the decoded frames may use together (50% by default). Before, the decoded frames alone could take 40% and the heap another quarter, so a large movie went to swap.
- All layers now decode on one shared pool of threads instead of one thread (and up to four more inside OpenJPEG) per layer. Settings > Network > Decoding sets its width (automatic by default: the performance cores minus two).
- Decoded JPEG 2000 frames are converted to 8-bit grey straight from OpenJPEG's memory, without copying every frame into a 4-byte-a-pixel Java array first.
- Counting the distinct levels of a frame for the layer readout no longer happens on the interface thread.
- Settings > Network > Long requests chooses when the next piece of a request over the server's 1000-frame limit is asked for: as soon as the previous one has opened (the default and how it always worked), all at once, when the previous one is 80% downloaded, or when it has finished.

### Fixes
- Started with `java -jar` from a folder other than the jar's own, the Mac build loads the Metal library that sits beside the jar, not a possibly older copy in the working folder (which died with `UnsatisfiedLinkError: jhv_mirror_prepare`). The packaged app is unaffected.
- A layer's Layer Options header puts its icon row on a line of its own above the description, so the description (name, time range, cadence, format, cache state) uses the whole panel width instead of a narrow column beside the icons
- A new layer is on screen the moment it is asked for. While the server builds a Helioviewer movie, or a LASCO listing is read, its row is named for what was requested ("SOHO LASCO C3, loading") instead of "Loading...", its options show the source and time range, and the coverage timeline draws a dashed bar over the requested range. The real layer replaces it in place when the server answers
- Loading a long LASCO FITS span no longer sits on "Loading..." for minutes before the first frame. The archive's day folders were listed one after another (47 days took about two minutes, each listing taking half a second to six); they are now listed several at a time, in the same order

### FITS library
- The HelioFITS Core in the Mac app is updated to heliad e183d0a: it adds the template RPCs that Refresh Data on a template (the sun pizza) uses, and finds a library folder made under the old Heliad name.
- A FITS button on each Helioviewer (JPEG 2000) layer's row asks HelioFITS Core for the FITS files behind the frames shown. Every Helioviewer frame carries the header of the FITS file it was made from; HelioFITS Core reads those headers the way it reads its own files and says how many frames it already keeps as FITS and how many it lacks. Fetch and open has HelioFITS Core get the missing frames, at the layer's own cadence and never more, and then opens every FITS file it holds for the layer as a new layer; the Helioviewer layer stays as it is. Open the N I have skips the fetch. Needs HelioFITS Core (Studio's own on macOS, the Cache Manager's, or HFCORE_CORE). The newest frames may not be in the archives as FITS yet
- Use FITS works without the Cache Manager: the macOS app carries its own copy of the FITS library engine (HelioFITS Core), at the version it was tested with, and uses it before any installed Cache Manager (HFCORE_CORE still overrides both). With no FITS library on the computer yet, Use FITS offers to make one at ~/HelioFITSLibrary, never in a folder that holds other files; a library on a drive that is not connected is said as such and its setting left alone. A Cache Manager too old for Use FITS is named as the cause instead of an error report
- Heliad is now two names: HelioFITS Core (the FITS library engine Studio carries) and the HelioFITS Cache Manager (the Mac app). Everything from before keeps working: an existing ~/HeliadLibrary and its settings, HELIAD_CORE and HELIAD_HOME, heliad:// links when an older Heliad.app is installed, and the SAMP message heliad.dataset.load beside the new hfcore.dataset.load
- Use FITS works for LASCO: HelioFITS Core now reads LASCO's slashed DATE-OBS (2026/04/25), so a LASCO dataset in the library has dated observations and its missing frames can be asked for again

### Data sources
- Helioviewer movies from the Royal Observatory of Belgium's server load again. That server sends each frame's FITS header as a separate piece of the stream, which the OpenJPEG reader did not follow, so every ROB movie failed with "readResolutionSet(int) is null" (frame counts also came out doubled). Movies from helioviewer.org were not affected

### App icon
- The iris icon joins the family look of HelioFITS Peek, the HelioFITS Cache Manager and Heliogram: its dividers are white instead of black, and the blue AIA 335 leaf is a full leaf running from the hexagon's right corner to the Sun's edge, so the red 304 leaf no longer spans the whole top. The new blue leaf and the cyan AIA 131 leaf are drawn from the real AIA frames of the same 2024-05-14 X8.7 flare the other leaves came from, by release/make_iris_art.py
- The iris icon's white dividers are twice as wide, 44 px at 1024, the same stroke as the HelioFITS Peek and Heliogram outlines. The ground around the orb is the family's violet-black, and the hexagon holds Heliogram's drawn Sun in place of the HFS letters, so one artwork reads at every size from 16 px up
- The iris sits in a squircle window inset on that ground, enlarged so the orb's edge falls outside the window's corners, and the .icns now shows the whole art shrunk into the icon body, as the asset catalog does, instead of cropping its middle
- The violet ground is lighter (#2F2263 to #15102A, was #171132 to #090711), the same lift made to the HelioFITS Peek, Cache Manager and Heliogram icons, so it reads as violet on a dark Dock

### From upstream JHelioviewer
- Fixes taken from JHelioviewer's development line: grid lines no longer duplicate and longitude labels sit on their meridians; the calendar's month and year pickers stay within the chosen month; the timeline's Y-axis zoom stays positive; annotation point radius is kept in saved states; footpoints interpolate between the right neighbours; blank samples are skipped in the minute band cache; mapped image files are sized before mapping; layer downloads bypass the HTTP cache
- Proxies: JPIP connections, including jpips, go through the configured proxy like HTTP does, and the stored proxy password is handled in one place
- Loading a saved state keeps timeline rows that belong to an active plugin (EVE, SWEK) instead of dropping them
- A JPEG 2000 frame whose XML header contains a bare ampersand now keeps its metadata (a regression from the move to OpenJPEG)

## HelioFITS Studio 0.8.7 (pre-release, 2026-10-21)

### New Layer
- New Layer is a button again, not a dropdown: it opens one window with a tab for each source. HV (JPEG 2000) streams Helioviewer's browse images, VSO (FITS) queries the Virtual Solar Observatory, Direct (FITS) opens a mission's own archive (PUNCH, SOAR, ASPIICS, MLSO) or loads LASCO from NRL, and Local FITS Library lists what the HelioFITS Cache Manager has already downloaded. The window has its own time range and time step (or frame count) at the top, which every tab uses. They start as the master ones beside New Layer each time it opens, and changing them affects only the layer being added, never the master range; PUNCH, SOAR and MLSO open on that range, PUNCH on that time step too. It opens on the tab used last. Layers > New Image Layer... (Cmd-N) opens the same window
- Before any FITS download (VSO, PUNCH, SOAR, ASPIICS, MLSO or LASCO), Studio looks in the FITS library for the same dataset over the same range. If it is there, it offers the library's copy, with Download Anyway and Cancel beside it; with no FITS library, or nothing matching, the download goes ahead as before. Helioviewer's JPEG 2000 is not checked, since the library keeps FITS
- Open Cache Manager, at the bottom of the window when the HelioFITS Cache Manager is installed, starts it to manage the library and download into it
- The Local FITS Library tab lists Spacecraft, Instrument, Detector, Wavelength, Product, Level and Cadence as columns of their own, each sortable. Cadence is the median gap between files, so gaps in the data do not inflate it (a polarization sequence reads as its spacing: COR1 shows about 20 s). Columns..., or a right-click on the column titles, shows and hides columns, remembered between runs; the combined Dataset name starts hidden

### Display Settings
- View > Display Settings (beside Theme) makes the app easier to read, two ways. Text size is a slider that resizes the text as it moves, with the layouts following; small labels, readouts and section headers follow it too. Under it, Headings, Body and Detail set one level at a time against it. All four run from 50% to 300% in 5% steps on one shared scale, printed once under the last, so section titles can be made large while the small labels and readouts stay small. Every slider applies as it moves. The window stays open beside the app, so sections can be unfolded and the app used while sizes change; Revert puts the sizes back as they were when it opened, and Done or closing keeps them. Interface scale (50% to 200%) changes everything together, text, spacing and icons, so nothing changes proportion, and applies when the app next starts; Restart Now does that at once, saving the session and reopening it. Neither scales the image itself. Settings > Appearance opens the same window from its Size row

### Multiview
- Each view zooms separately by default. View > Separate Multiview Zoom is on for new installs and is now remembered between runs
- Zoom to Fit in Multiview fits each view to its own layer, and Reset View does the same when the views zoom separately. With Separate Multiview Zoom off it works as before. In Helioradial each view zooms until its layer's field reaches the edge, through the warp as drawn, so a SUVI view magnifies onto the disk while a PUNCH view stays wide. Orthographic without a crop fits each layer's frame; the other projections frame the same way whatever the layer
- Turning Multiview on fits every view, so each one starts filled
- View > Zoom to Fit New Layers in Multiview (on by default): a layer added while in Multiview is fitted to its own view, and the other views keep their zoom. It needs Separate Multiview Zoom

### Compare
- A Compare palette on the toolbar (Tools lists it too): pick layers A and B, then Blink between them at 0.5 to 8 Hz, or Swipe a vertical divider across every viewport with A on one side and B on the other. Neither layer is switched off or changed, and Off stops the blinking. The choices are saved with the session, never the blink phase
- Compare's Difference shows A minus B in the files' own units, each layer's stretch undone first, in place of A with B hidden; grey is no difference, and the note under the buttons gives the value white and black stand for. It refuses, and says why, when A and B cannot mean the same thing: no physical units, RHEF or another filter on, a running or base difference of their own, different instruments or units (BUNIT), or an asinh or log stretch (choose Gamma). A different size, product or time is said, not refused. The layer readout badges it [Compare: A minus B], a view, not a calibrated product. Neither layer changes, and Off restores both
- Layers > Duplicate Layer (also in the palette) adds a copy of the selected image layer, so RHEF on against the same data raw is one click

### Welcome
- The Welcome window has an Open Demo card, also Help > Open Demo Scene: a new session with the bundled SDO/AIA 171 sample image and RHEF on. Nothing downloads, so it opens offline. Start New Session's question comes first when there is work to lose
- The Welcome window shows a tip under the start cards, a different one each time it opens
- The Welcome window has Settings... and Display Settings... buttons beside Open Change Log. Display Settings opened from there moves the Welcome window aside while it is open, so the change can be seen on the app

### Help
- Help > Tours lists every guided tour. A second tour, RHEF and filters, shows the Filters palette, the Filter row in a layer's Intensity options, how to read an RHEF image (a visualization, not a calibrated radiance) and how to find a filter by name. On an empty canvas it loads the bundled AIA 171 sample first, as Getting started does

### Layers
- Each layer's readout opens with what it shows, such as "EUV 171 Å (Fe IX, log T 5.8)" for AIA, "white-light total brightness (includes the F corona)" for LASCO C2 and C3, or the PUNCH product ("total brightness, average mosaic, Level 3 (background-subtracted)"). Every label comes from a sourced instrument note; anything without one, such as SUVI, EUI, WISPR, ASPIICS and CCOR, reads "unknown". The Image Information window carries the same line in its title
- Badges after it flag what changes how to read the picture: RHEF: visualization, running or base difference, provisional LASCO (the frame's monthly background could not be fetched) and quickPUNCH. Hover the readout for what each one means
- A LASCO layer has a Background section between Display and Intensity. Its switch takes NRL's monthly minimum image off each frame (on by default, as before) or shows the frames as the archive serves them, in DN; the choice is per layer and saved with the session. The line under it says what the frame on screen got, and Preview shows that frame's background, the two monthly images blended in time, in DN/s, following the frame while it is open. The readout now says "white-light brightness minus the NRL monthly minimum background" for a frame the background came off, and keeps "includes the F corona" only for a frame shown without it
- The Background section's checkbox turns the subtraction on and off whatever the source, and a Source menu under it chooses the background. Auto: NRL, interpolated finds and blends the two NRL monthly images around each frame, as before and by default; Auto: NRL, nearest uses the one closest in time. Local file subtracts one FITS file of your own from every frame, and Local pair two dated ones, blended by where each frame falls between their DATE-OBS; outside those dates the nearer file is used and the status line says so. A local file is put in DN/s the way the frame is, (BZERO + raw x BSCALE - OFFSET) / EXPTIME, so a raw level-0.5 frame or a minimum image both work. It is refused, with the reason under the switch, when it has no EXPTIME, is not the frame's size, or cannot be found, and a pair when a file has no date or both have the same one. A different detector, filter, polarizer or a roll more than 1° away is used and said. Choosing a source turns the subtraction on, applies to the selected LASCO layers and is saved with the session; Preview shows the chosen background and names its file or files. The readout says "white-light brightness minus a user-supplied background" for a local one
- Show as layer, beside the Source menu, adds the background as a layer of its own: one frame per frame of the LASCO layer, written as FITS with each frame's own time and pointing, in DN/s, exactly what was taken off. It plays in sync and can be blinked or swiped against the frames in Compare; its readout says "the background subtracted from the LASCO frames, in DN/s", and it is never given a background of its own. Frames without one are listed. The Preview window now also closes with Escape

### Playback
- The Clock row has an Achieved box, off by default. Ticked, it shows the frame rate playback actually reaches over the last two seconds, beside the Play rate it asks for, so a RHEF movie can be timed against the same movie without it. The FPS at the bottom left counts canvas draws, which is not the same thing

### RHEF controls
- The Υ button beside the Filter list is greyed, not hidden, when the filter is not RHEF, and its tooltip says to choose RHEF to use it
- Its sliders are named Shadows (Υ low) and Highlights (Υ high), and a screen reader announces them by those names
- A small curve beside the sliders draws the shape they give RHEF output, the same two-sided curve the renderer applies
- A Look menu sets both sliders at once: the defaults, or Neutral (1.00 / 1.00, a straight line)
- Hold to compare shows the layer without RHEF while it is held, for that layer only; nothing is saved, and a session saved meanwhile still records RHEF

### Animation
- An animated control's lane in the Timeline panel has a band of its own above the plot, so it no longer draws over the HEK events or the layer coverage rows. The panel grows by the band when a control is animated
- Selecting an animated control's row lists its keys with their time (UTC), value and easing, each editable by typing; a typed time is taken exactly, not snapped to a frame. Add key puts one at the playhead and Delete key removes the selected one

### FITS library
- When the HelioFITS Cache Manager (the separate app that downloads solar data and keeps it in one library) has a library on this computer, the New Image Layer dialog gets a second tab, Local FITS Library. It lists the library's datasets with how much of the master time range each one reaches, marked as in Load from Cache, and how many frames fall inside the range. Add loads each selected dataset as a layer from its frames in the range; a dataset with nothing in the range loads whole, asking first above 1,000 frames. Open in Cache Manager, shown when the Cache Manager is installed, hands the range to it to search for more. With no FITS library the dialog is unchanged, and Studio's own downloads and streaming are untouched
- When a FITS library is on this computer, every FITS file Studio downloads is also added to it. Studio caches and loads the file exactly as before, and without a library nothing changes

### Sharing
- File > Quick Share records the scene once as a looping movie with the Share anywhere preset and shows the file in Finder (the file manager elsewhere). It lands in Exports under the usual time-stamped name; your own recording mode, size, format and preset are left as they were
- Edit > Copy Frame puts the current view on the clipboard as an image
- File > Share Scene... saves the session as a .jhv for someone else, with your home folder written as ~. Local files outside the cache are listed first so you can decide whether to go ahead, and the open session keeps its own name
- Load from Cache has Quick Look (macOS), which previews the selected files, and Dataset Folders, which builds `~/HFStudio/Datasets`: one folder per dataset with a link to each cached frame, for browsing in Finder or a shell. Only links are written; the cache is never touched. File > Show Dataset Folders opens it directly; on Windows, where links need Developer Mode, each folder gets a files.txt listing the cached files instead
- On a Mac, Finder lists HelioFITS Studio as the app for .jhv sessions, and as a second choice for FITS files

### Send to Python
- Layers > Send to Python, also the Python button on the layer panel, writes the active layer's FITS files to `Exports/python-<time>` as science FITS: physical values in double precision with only BZERO and BSCALE applied (BLANK becomes NaN), the original header kept and the session added as HISTORY, none of the display steps. A manifest.json and a sunpy snippet come with them, and the snippet goes on the clipboard
- With a SAMP hub running, each file is also sent as image.load.fits, so astropy or another SAMP tool can pick it up; `extra/samp/receive_fits.py` is a ready receiver. The message at the end says how many SAMP clients received the files, or that none was listening
- A LASCO frame has its bias (the OFFSET header keyword) subtracted, as the viewer does, and the manifest says so; it also warns that the exposure division and the monthly background are not applied. A LASCO frame with no OFFSET card is left alone, and the manifest says that too
- One export runs at a time. While it works, the layer's Python button counts the files ("Exporting 2/5..."), the menu item and the other layers' Python buttons are greyed out, and the activity light in the footer names the export, so a second click no longer writes a second folder and snippet

### PUNCH
- The status bar shows the time of the active PUNCH layer's newest frame and its age, in amber once it is more than a week old
- Layers > PUNCH Latest loads the newest day of the averaged clear mosaic (CAM, Level 3) in the Helioradial projection with RHEF on
- PUNCH Live refresh, in Settings and off by default, adds a Live box to PUNCH layers. Ticked, it checks the archive every 15 minutes and loads new frames as a new layer, never removing old ones; it only checks while the archive's newest day is less than a week old

### Command line
- `-export png -out <file>` writes the current view as one PNG with the session stamped in, then exits, with no reopened session, no autosave and no dialogs
- The help lists every option, double-dash spellings work too, and an unknown option, a missing value or a bad `-export` is reported. The exit code says what happened: 0 done, 1 runtime error, 2 usage error, 3 input not found, 4 export failed

### Export
- A fresh install records with the Share anywhere preset (H.264, 8-bit 4:2:0, keyframes every half second), the one that plays in every player, browser and slide deck. A setting already chosen is kept
- Every MP4 now carries its colour description in the container too, where QuickTime, Keynote and PowerPoint on a Mac read it first. It said "unspecified" before, so an HDR video was not recognised as HLG there and an ordinary one was left to a guessed gamma
- The Presentation preset is now H.264 at a high quality setting, 8-bit 4:2:0, so a movie made for a talk plays from PowerPoint, Keynote and Google Slides on whatever laptop is at the lectern, and in QuickTime, Windows and every browser. It was 10-bit H.265, which a Windows laptop or PowerPoint usually has no decoder for. A preset you saved under that name is yours and is left alone
- H.264 movies larger than 4K (3840x2160, or 3072x3072 square) are scaled down to fit, keeping their shape: a 4096x4096 H.264 file is Level 6.0, which opens in VLC and shows nothing in QuickTime or PowerPoint. H.265 and FFV1 keep the full size
- H.264 and H.265 movies are written in limited (16-235) video range, the convention every player assumes, instead of full range, which some players apply inconsistently. FFV1, PNG and EXR keep every level
- Quick Share records at up to 1920 pixels on the long side, the size every phone, chat preview and slide deck is happy with; your own recording size is left as it is
- The Archive, Dome projection and HDR video presets say in their description which players open them (VLC or ffmpeg for the first two; on Windows, HEVC Video Extensions for the third)
- A movie or PNG made with RHEF on records each RHEF setting it used (an `rhef_stamp` line with the convention, the deviations and the Υ pair) in its provenance, beside the existing caveat

### LASCO
- LASCO frames shown with the monthly background removed no longer keep the camera's bias level (the OFFSET header keyword). Every such frame was too bright by OFFSET / EXPTIME in every pixel. Pictures with RHEF on look the same; linear, gamma and difference views change

### Data sources
- Helioviewer movies from the Royal Observatory of Belgium's server load again. That server sends each frame's FITS header as a separate piece of the stream, which the OpenJPEG reader did not follow, so every ROB movie failed with "readResolutionSet(int) is null" (frame counts also came out doubled). Movies from helioviewer.org were not affected
- The ASPIICS Kind menu no longer lists every file as a kind of its own. The per-file sequence number in ASPIICS file names (such as 163040060001 or 1630400A0001) was taken as part of the kind, so a 122-frame search offered one "(1 frames)" entry per file. Kinds now differ only by the suffix that sets them apart, such as `v03`

### Projection
- Sliders in the Projection palette that do nothing in the current projection (Warp, Disk, Crop, and Field in the Observer sky box) are hidden instead of greyed out, so they no longer look broken. They come back as soon as you pick a projection that uses them
- The Surface button steps through plane of sky, celestial sphere, then Thomson sphere, so the celestial sphere comes first. Plane of sky is still the default, and saved sessions open unchanged
- When the Viewpoint layer follows a location, the Surface button skips the Thomson sphere (with the same warning) instead of getting stuck, so it always cycles back to plane of sky
- In the observer's sky over Helioradial, choosing the celestial or Thomson sphere now moves the imagery as well as the grid and limb. Before, the picture stayed on the plane of sky while the overlays moved, so the two drifted apart away from the Sun
- A new "Surface from" button, under Surface, picks which observer the sphere is measured from in the observer's sky over Helioradial. Viewpoint, the default, puts every layer on one surface that matches the grid and limb. Image observer puts each layer on the surface of the observer who took it, and the grid and limb follow the active layer. Saved sessions keep the choice; older sessions open with Viewpoint. Before this, the imagery used the image's observer and the overlays used the viewpoint, so the two sat slightly apart whenever those distances differed

### Timelines
- The Timelines toolbar button, and Animate, show the timeline plot when the panel was folded at launch. Before, the panel opened blank, and timeline layers added afterwards were listed but never drawn
- The HEK events row (listed as SWEK Events), and the coverage and radio rows, have an X while shown. It hides the row, as unticking it does; they cannot be deleted, since nothing could add them back
- The events row keeps drawing newly downloaded events after loading one session and then another. Before, it could stop updating until the timeline was panned or zoomed

### Tracking and playback
- The Track CME panel and the comet panel (Tools > Find Comets to Track...) have a Cancel button beside their status line. It stops tracking and puts the warp and crop back as they were before tracking started, even after switching between CMEs, comets or modes. The jump of the playhead and the switch to Helioradial stay
- In the Playback tab, the Preset row and the Format disclosure no longer draw on top of each other


### Smaller fixes
- The Timeline Layers section no longer shows as empty stripes. When the sidebar gave it a pixel less height than it asked for, its New Layer row collapsed to nothing and its list was drawn above its own top, so only the row shading showed (seen in the Sarah Gibson session as timeline layers rendering nothing)
- In Playback and Recording, Format, Pixels and the two checkboxes under them sit in the section as rows of their own, instead of behind a fold-down headed with a summary such as "FFV1, RGB, 16-bit"
- A movie export says how far it has got, in the footer beside the FPS: the frame being recorded (of how many, for one loop), then the frames encoded, then that the file is being written, and nothing once it is done. The activity light keeps spinning until the file is closed; before, it stopped when capture ended, and a long export then showed no sign of life while it encoded
- The layer readout no longer sits in a tall empty box. It keeps its tallest height so it does not jump while frames stream in, but one squeezed layout could pin that at a word per line; the height now starts over when the panel's width changes
- A session reopens on its own master time range. When Helioviewer's list of datasets arrived after the session had loaded, which at startup it often did, the range was reset to the last two days of data
- The packaged Mac app always loads its own Metal library. Started from a folder holding an older copy, it could load that one and fail to open; starting from Finder was not affected


## HelioFITS Studio 0.8.6 (pre-release, 2026-10-11)

### Feedback
- Send Feedback and the Report this... button on error dialogs now reach Gilly. Until reports can be sent directly, the button reads Send by Email...: it opens an email to gilly@nwra.com in your mail program, with your note, the version, the system and the top of the error filled in, and shows the full saved report (and screenshot, if you took one) in Finder or your file manager so you can attach it. Before, a report only waited in `~/HFStudio/Outbox`
- When direct sending goes live, this version picks it up by itself, with no update: Send then delivers the report, and Email Instead... stays as the second choice

### Sessions
- File > Export Session with Data saves the session plus a `.data.zip` beside it holding every local file its image layers read, so a session built on your own data opens on another computer. Archive layers are not packed; they download again there, as before. The zip carries a manifest with a SHA-256 for each file, and both files are written to a temporary name and renamed into place, so an interrupted export never leaves a half-written file under the real name
- Opening a session whose local files are not on this computer takes them from the `.data.zip` beside it, checks every file against its checksum, and unpacks them once under `~/HFStudio/SessionData`. Files still on disk are read where they are. Dropping the `.data.zip` itself on the window opens the session inside it
- A session whose local files are missing, with no archive to supply them, now says how many will not load instead of dropping those layers silently
- A session saved on another computer looks for its local files beside the .jhv and in its .data.zip before giving up, loads the frames it finds, and reports the rest once per layer (how many, one example path, and to export with data) instead of one dialog per file or "Empty list of views"

### Data sources
- The VSO tree offers STEREO SECCHI EUVI as four channels, 171, 195, 284 and 304, instead of one entry that returned a single wavelength. A file name whose time stamp happened to contain a channel number no longer narrows a query to a few frames
- The SOAR dialog has a Variant menu: EUI FSI 174 and 304 name their standard image, short-exposure and disc-occulted products in plain words with a tooltip from the EUI Data Manual, and open on the standard image; "all variants" shows every one
- The ASPIICS dialog explains bt, fe, he, pb and pa in tooltips, and when one product comes back as more than one kind of file it labels each frame with its kind and adds a Kind menu that opens on the kind with the most frames; "all kinds" shows every one

### Overlays and loading
- A fresh install opens with every section of both sidebars collapsed; each section then opens the way it was last left
- The Timestamp overlay can show the layer name after the time (Show layer name, on for new sessions), not only in multiview
- The timestamp moves clear of the miniview when both sit in the top-left corner
- A layer that is downloading shows the megabytes received as well as the frame count, so a slow archive no longer looks frozen, and frames that failed are counted as failed rather than as cached

### Updates
- HelioFITS Studio now says when a newer version has been released. A few seconds after it opens, at most once a day, it asks GitHub's list of releases (a release that is published and has a download for this computer, never one that is only planned), and shows the new version's notes with Download and Install, Later and Skip This Version. Help > Check for Updates asks at any time, including about a skipped version. Settings, "Check for updates at startup", turns the automatic check off; with no network it stays silent
- Download and Install first saves the session and copies the sessions, autosaves, recovery copies and settings to `~/HFStudio/Backups/before-<version>-<time>`. If the save cannot be confirmed, or any copy fails, the update stops and nothing is downloaded. Nothing is moved or deleted
- The new version downloads to the Downloads folder with a progress bar and Cancel, is checked against the size and SHA-256 the release lists, and is then opened: on a Mac the disk image's window, to drag HelioFITS Studio onto Applications; elsewhere the file in the file manager. An Intel Mac gets the Intel disk image, or the cross-platform zip (which needs Java 25) when the release has no Intel image. Quit Now quits the usual way, which saves the session, and the new version reopens it

## HelioFITS Studio 0.8.5 (pre-release, 2026-10-07)

### Starting
- A Welcome window opens on launch with the version, What's New for this version (read from the app itself, no network needed), and four ways to start: Continue, Start Blank, Open Session and Take the Tour. Help > Welcome to HelioFITS Studio reopens it, and a checkbox stops it opening at startup
- Startup can start blank instead of reopening the last session (in the Welcome window, or Settings under the startup state). A default session set from the File menu still opens first. A blank start keeps the last untitled session as "Untitled before blank start <date>" at the top of Open Recent
- Start New Session puts back the scene a fresh install opens with: the projection, the camera mode and the grid, viewpoint and timestamp settings reset too, not only the layer list
- An empty canvas says what to do: drop a FITS or JPEG 2000 file on it, or choose New Layer. The hint never appears in a recording or an export

### Finding things
- Help > Search Controls (Cmd-K, Ctrl-K elsewhere) finds any menu command or named control by its name or words from its tooltip. Enter runs the command, or opens the control's section or palette and points at it with the tour's spotlight
- Dropping a folder on the window opens the image files directly inside it as one layer, as choosing them all in File > Open does (it asks first above 200 files)
- A dropped file that cannot be opened is named in a message that says what can be dropped; before, nothing visible happened
- File > Open and dropping accept the same files, now including .fit, .fz and gzipped .fts and .fit. A drop now also takes .zip, as File > Open already did
- File > Open Exports Folder, and a Show in Finder (Show in Folder elsewhere) button on the movie-ready and file-ready dialogs

### Presentation mode
- Presentation mode draws at the Recording pixel size and scales it to the projector, so the picture on the dome matches a recording
- With a second display, the main window stays on your screen exactly as it is, every control working, and the projector shows a full-screen mirror of its picture. The mirror is read back every frame the projector can paint, at the projector's resolution at most. This replaces the separate presenter window and its small preview
- With a projector that does not report HDR, the picture is drawn at standard brightness on both screens while the mirror is up, since that copy cannot carry HDR; before, everything above white clipped on the projector. Esc brings HDR back on your screen
- A projector or monitor that reports HDR (with High Dynamic Range switched on for it in System Settings > Displays) gets the HDR picture instead: a second Metal layer drawn straight from the canvas, with no 8-bit copy. Both screens then share the smaller of their two headrooms, so neither clips. Any other display keeps the standard-brightness mirror
- Hold the Present button for the output aspect and long side, the size the room sees

### Smaller fixes
- Left and Right step one frame back and forward when the picture has focus, as they already did on the time slider
- Hold Undo or Redo for the whole list of steps, newest first, and jump back or forward several at once
- Playback and Recording > Output has a Canvas box: the live canvas is drawn at the Recording size and scaled to the window, as presentation does, so a small size such as 512 gives a decimated, low-latency canvas
- Double-clicking a layer slider (Opacity, Blend, Sharpen, Enhance, Upsilon, the alignment offsets) or the Projection palette's Warp, Disk and Field returns it to its default, the same value the section's revert uses, not to whatever it was when the panel was built
- The last five error and warning dialogs that lacked it (preset name, movie and layer date ranges, Levels in data units) now offer Report this...
- LASCO sessions record whether reading the headers for pointing finished, so a finished check is not repeated on every reopen and a failed one is tried again. Sessions saved before this with an empty pointing table check once

## HelioFITS Studio 0.8.4 (unreleased)

### Playback
- A movie plays without the mouse over the picture. One layer slower to decode than a movie frame used to hold the whole picture still until something else asked for a redraw, which in practice meant moving the mouse
- Every layer shows every frame. The movie waits on each frame until all layers have drawn it, so a slow layer such as a PUNCH mosaic with RHEF is no longer skipped; a layer that has not answered in two seconds is left behind for that frame so it cannot stop the movie
- Upcoming frames are decoded in parallel ahead of the playhead, so PUNCH with RHEF plays at the movie's own rate once the first frames are in. Decoded frames stay in memory, so a movie replays without decoding again
- Decoded frames may now use up to 40% of the computer's memory (at least 4 GB) instead of a fixed 8 GB. A 4096 x 4096 PUNCH movie of about a thousand frames needs about 31 GB; with 8 GB the cache filled partway through, then threw away frames decoded ahead of the playhead before they were shown, and playback fell to about 4 frames a second
- Frames are decoded ahead in whichever direction the movie is going, so a movie playing backwards or swinging, or a scrub to the left, gets the same lookahead as forward playback
- LASCO monthly backgrounds stay loaded (up to 64 of them) and load independently of one another. Every LASCO frame used to wait behind any background being fetched, and a two-month C2 and C3 session loaded its backgrounds 2,423 times
- PUNCH frames decode several times faster, with every value unchanged: RHEF works directly on the half-float image and sorts and ranks each ring with less work, and PUNCH's compressed tiles are unpacked by the app's own fast decoder. A first pass through a 4096 x 4096 PUNCH movie with RHEF and two LASCO layers now keeps up with 30 frames a second
- A movie plays at the rate set under Play. The clock used to schedule each frame from when the previous one actually fired, so every late frame delayed the rest, and 34 frames a second played at about 30. A Clock switch under Play keeps the old clock (Swing timer) for comparison with the new one (Fixed rate)

### Layers
- A Helioviewer layer longer than 1000 frames loads whole. Helioviewer builds at most 1000 frames per movie and thinned the cadence past that; such a request is now asked for in pieces of at most 900 frames that join into one layer. "Get all" still leaves the cadence to the server. Frame count now goes to 20000
- Levels shows the data values drawn as black and white wherever the layer has them (FITS layers without RHEF or a difference), and clicking them lets you type both. Other layers keep the percentages
- Reset All on an image layer's Layer Options header puts Display, Intensity and Geometry back to their defaults in one click, for every selected layer. The FITS clip and scale stay, as with Intensity's own revert
- The open hand shows only over image-layer rows; overlay and camera rows keep the arrow. Every row still drags to reorder

### Undo and redo
- Edit > Undo and Edit > Redo (Cmd-Z and Shift-Cmd-Z), and Undo and Redo buttons at the left of the toolbar. The menu names the step, such as "Undo Levels change" or "Undo Colormap change"
- A layer's colormap, Levels and other display settings, its filter, showing or hiding it, adding or removing a layer, the grid, the camera's settings, the projection, annotations, and the playback and recording settings can be undone. A drag is one step, taken when the mouse is released, and edits made in quick succession are one step. Up to 50 steps are kept
- Undoing a display change keeps the loaded movie; nothing is downloaded or read again. Undoing the removal of a layer reads its files back from the cache
- Not undone: changing what a layer loads (its time range, cadence or dataset), the master time range, timelines and automation tracks, PFSS, event, point-cloud and model layers, and panning or zooming the view
- Opening a session, Start New Session and Revert to Saved start a new history. While you are typing in a text field, Cmd-Z belongs to the field

### Sidebars
- Dragging either sidebar's edge resizes it. The width changed underneath but the layout did not follow, except when something unrelated happened to refresh it

### Downloaded data
- Files in the download cache (`~/HFStudio/FileCache`) are named after the file they came from, with a short hash before the extension, such as `PUNCH_L3_CAM_20260326062334_v0l_1a2b3c4d5e6f.fits`, so other programs can find and open them. Files cached by earlier versions are renamed the first time they are used again. An earlier version of HelioFITS Studio does not know the new names and downloads such a file again

### Export
- Every export says what made it: the build (version, revision and commit), when, from which data, and the whole scene. Movies carry it in their comment field, PNG frames in a text chunk named hfstudio, EXR frames in an hfstudio attribute beside jhv. Your home folder is written as ~
- Drop an exported PNG back on the window to reopen the scene it was made from. The scene is saved as a new session file beside your others and opened from there; nothing is overwritten
- File > Copy Provenance puts a block on the clipboard naming the build, the data and what to cite
- The timestamp layer's Annotations section has a Credit line, off by default, for talks and shows. With RHEF on it says the picture is not a calibrated radiance
- The About window shows the build as version, revision and commit, and says when it was built from uncommitted changes

### Help
- Help > Take the Tour points out the main controls one at a time: the picture, adding a layer, the layer list and its options, playback, the Timelines pane, Projection, recording, and where to find help. The rest of the window is dimmed while each control is shown. Esc leaves the tour; the arrow keys or Enter step through it
- The first launch offers the tour once, in a small card in the corner of the picture. Not now leaves it in the Help menu

### Feedback
- Help > Send Feedback... sends a problem, a request or a question to the developer from inside the app, with no account and no website. Tick boxes add system info and the last 300 lines of this run's log (on), the current session and a screenshot of the main window (off); Preview shows everything before it is sent, and your home folder is written as ~
- Error, warning and crash dialogs have a Report this... button that opens the same window with the message and, when there is one, the stack trace filled in
- This build has nowhere to send reports yet: they are saved in `~/HFStudio/Outbox`, with Copy to Clipboard and Email Instead offered, and a later version sends them when it starts. A sent report moves to `Outbox/sent`; none is deleted

## HelioFITS Studio 0.8.3 (pre-release, 2026-09-23)

### Multilayer FITS, including PUNCH
- FITS files that hold more than one image now load. PUNCH's polarized mosaics (PAM, PTM) carry two or three images in one file, and earlier builds refused them. Each image is named from the file's own `OBSLAYR` keywords, such as Polar_B and Polar_pB
- The first time such a file is loaded, HelioFITS Studio asks which image to show. Afterwards, the **Image** row in the layer's Display section, just below Color, switches between them. A saved session remembers the choice and does not ask again
- PUNCH files that are already downloaded load the same way, from the cache or from disk
- Known issue: while a layer is still downloading, the dropdowns in its options are hard to open and can close by themselves. Choose the image before starting a long download, or let the download finish first

### Loading
- Multi-frame FITS layers (PUNCH, LASCO, VSO) grow as they download. Each frame joins the movie and the timeline as it arrives, rather than everything appearing at the end, and the playhead stays where it is
- The layer's status says what is happening: Connecting, Restoring from cache, Downloading (frames downloaded and frames read from the cache counted separately, with the transfer rate), and Waiting on host when the archive has sent nothing for five seconds
- At most four frames download at once, so they finish one after another instead of all crawling in together
- Frames that fail to arrive are listed on the layer, and its Refresh button fetches them again
- The frame count sets how many LASCO and SUVI frames are requested from the VSO. It had been stuck near 97

### Display defaults
- FITS clipping defaults to the 0.5 % percentile instead of 0.001 %. The narrower range keeps PUNCH's polarized planes from rendering near white, at the cost of saturating slightly more of a bright coronagraph frame
- The HDR canvas is off until it is turned on, so a picture looks the same on a projector or in a screen share as on the Mac's own display
- Exports default to a square (1:1) frame
- The automatic crop frames the edge of the widest field rather than its corner, so a PUNCH mosaic fills the view (about 227 R☉ rather than 474)

### Projections
- The Crop is a circular cut at every warp setting. It used to renormalize the warp, which made it behave like a second zoom whenever the warp was not linear; now the warp stays fixed by the loaded data and the Crop only decides where the picture stops. A flat Helioradial figure made with both a crop and a non-linear warp will look different from before; with the warp linear nothing changes
- The radial grid lines up with the image under a warp in flat Helioradial, where it had been warped twice

### Comet tracking
- A Track Comet panel beside Track CME lists the comets that could be in the field during the movie, and marks where the chosen one is in each frame. The list follows the movie's time range

### Interface
- The layer options, Display and Intensity sections stay open
- Scrolling a sidebar scrolls it, instead of being caught by whichever slider or dropdown passes under the pointer
- A layer alone in the scene drives the movie, so it plays without first being selected
- The time-sync button sits with the layer's other buttons, beside Refresh
- When nothing loaded is in view, the timeline trims itself to the loaded data
- The movie no longer waits for the mouse when one layer is slow to deliver (the wait is capped at 120 ms), and a new layer's first picture appears as soon as it arrives
- Window > Log shows the log as it is being written. Load from Cache has moved to the Layers menu

### Name
- The application is called HelioFITS Studio again, and installs as `HelioFITS Studio.app`. HFStudio stays its technical name, as in 0.8.0 to 0.8.2: the downloads are still `HFStudio-<version>`, the settings folder is still `~/HFStudio` and SAMP still sees `HFStudio`, so nothing a 0.8.2 user has needs to move
- The repository is `GillySpace27/HelioFITS-Studio`, its original name, and the download page is `gilly.space/heliofits-studio`. Every earlier address forwards: the repository's names since September, and `/hfs`, `/hfstudio`, `/punchstudio`, `/jhv` and their capitalized forms on the site
- Between 2026-09-21 and 2026-09-23 the development builds were called PUNCHStudio. Nothing was released under that name; settings those builds wrote to `~/PUNCHStudio` are carried into `~/HFStudio` if that folder does not exist yet

### Icon
- The icon is the sun-pie iris again, lettered HFS: six wedges of the Sun at six wavelengths around a dark hexagon, an aperture made of solar images. It went to the HelioFITS Peek plugin for a day and came back; HelioFITS Peek keeps its AIA 171 Sun. A ladder of instrument rings was drawn for this release and dropped, because below 64 pixels it read as a grey target
- HFS is set at 128 pixels and above, the application's technical name as its downloads and settings folder carry it. At 64 and below the iris is plain, since letters there only smudge and the six wedges still read as a rosette. `release/iris_plain_1024.png` is the unlettered source art
- The Mac bundle now carries a compiled asset catalog as well as the .icns, because macOS 26 draws a .icns-only application on a grey plate at 16 and 32 pixels whatever its artwork does. The catalog is given the art unmasked, since macOS applies its own shape and insets anything that arrives already shaped
- Windows gets a .ico with the same per-size artwork, so its small icons are not shrunken copies of the large one either

### Fixes
- Restoring a session with LASCO layers no longer re-reads every header. 0.8.1 saved what the pointing probe concluded but only believed it back if it had found something to lend, and a movie clear of the 2025-08 gap has nothing to lend, so the usual case probed again on every restore
- `-state` opens a session and the window now belongs to it, so autosave and quit write back to that file. It used to load the named session but keep saving to whichever session the window remembered from the previous launch, so opening A and quitting wrote A's scene over B

## HFStudio 0.8.2 (pre-release, 2026-09-19)

A new name and icon, and a download for every platform that carries its own Java.

### Name and icon
- Rename the application to HFStudio. HelioFITS Studio was too easily confused with the preview plugin, now HelioFITS Peek. The repository is now `GillySpace27/HFStudio`, and GitHub forwards the old addresses
- Register with SAMP as `HFStudio`, so a script that finds the application by its old name needs the new one
- A new icon that fills the macOS squircle and reads HFS. macOS 26 had been shrinking the old one onto a grey plate on every fresh install

### Downloads
- A signed and notarized dmg for Intel Macs beside the Apple Silicon one, built from an Intel JDK and tested under Rosetta, not yet on an Intel Mac
- Windows and Linux packages that carry their own Java, attached to the release by CI only once each has started, drawn an image and decoded a JPEG 2000 file with its bundled OpenJPEG. Nobody has used them on real hardware yet, and the Windows build is not code-signed, so SmartScreen warns on first run
- Every package carries a trimmed Java runtime and only its own platform's native libraries, roughly halving it: the Mac app bundle goes from 319 MB to 153 MB

### Fixes
- Changing the filter with two or more image layers selected no longer throws
- When a computer's graphics cannot start (Metal, Direct3D 11 or OpenGL), HFStudio says so in words and says where the log is, instead of showing a stack trace
- The log records which OpenJPEG was loaded, and from where

## HFStudio 0.8.1 (pre-release, 2026-09-18)

Fixes found in use of 0.8.0, mostly on LASCO and PUNCH data, and a clearer layer options panel.

### Coronagraph data
- LASCO frames whose header lost its pointing keep the borrowed roll when a session is restored, not only when the data is first queried; a movie across the 2025-08 C2 gap no longer flips 178° partway through. The borrowed pointing is saved with the session, so a restore needs no extra header reads
- The mask reaches the whole field of wide-field data: masks were capped at 32 R☉, so on a PUNCH mosaic the outer handle blanked the image one step from the top and the inner handle stopped halfway
- The mask slider rescales once a layer's first frame arrives, rather than keeping a 0 to 1 R☉ scale for the session
- Sector direction and opening apply to every selected layer, like the other rows, each keeping its own other half

### Display
- Grid: a dashed solar limb circle that faces the camera from any angle, to show where the Sun is and how big, and a Main grid switch that hides the grid itself (or the helioradial rings and spokes) while leaving the other overlays up
- A layer's options are grouped into sections whose headers say what each one holds and what is changed
- Switching theme no longer crashes from the macOS menu bar, and the playhead strip, the cache dialog's status line and the CACTus Track button follow the new theme without a restart

## HFStudio 0.8.0 (pre-release, 2026-09-16)

The first pre-release under its own name (then HelioFITS Studio), for testing ahead of 1.0. It joins the PUNCH and coronagraph work of the preview builds with upstream JHelioviewer's development through 14 September 2026 in a single line. Every entry from this heading down to the JHelioviewer 5.5.0 heading belongs to this release.

### Consolidation
- Merge upstream JHelioviewer's timeline overhaul (HAPI catalogs, stacked and predefined plots, warning levels), its export refactor with failure reporting, the LWJGL and ANGLE updates, toolbar visibility and timeline maximize controls, and its grid allocation work
- Native LASCO FITS from NRL take their CROTA, so frames recorded while SOHO is rolled are no longer upside down; Helioviewer's pre-rotated LASCO JP2s are left as they are
- LASCO frames whose header lost its pointing borrow it from the nearest frame of either telescope (C2 CROTA is C3's plus 0.732°), and every borrow is logged
- Give PUNCH mosaics an inner occulter radius so their no-data center no longer paints an opaque disk over layers beneath (by @GillySpace27)
- Native PUNCH mosaics, which name PUNCH only in OBSRVTRY, get that inner occulter too
- Every product code in the PUNCH dialog explains itself on hover
- Grid labels and viewpoint markers keep their share of the frame in exported movies and images
- The update check reads the released VERSION file; it used to build a malformed address
- Decode JPEG 2000 with OpenJPEG instead of Kakadu, whose non-commercial licence does not reach a fork: the JPIP cache, the codestream rebuild, the box reader, the image source and the decoder are all new, and a fully delivered frame decodes pixel for pixel identically to the same frame's file
- Frame a newly opened dataset the way Reset View does, with View > Reset View for New Layers to turn it off
- Rename the application's threads, default export name, icon and launch scripts to HelioFITS Studio, and move files that belonged to upstream JHelioviewer or to the preview builds into `archive/`

## JHelioviewer 5.11.0 (pending)

### Display and rendering
- Add glTF/GLB model layers with surfaces, lines, points, textures, transparency, and lighting
- Improve rendering quality, performance, and memory handling
- Use consistent percentile clipping across FITS sequences to reduce brightness flicker, and remove ZScale
- Fix MGN numerical artifacts and refresh queued and difference images when changing filters

### Interaction and UI
- Improve mouse interaction and allow holding X, Y, or Z to override the default rotation axis (normally Y) in Rotate Axis mode
- Allow multiple dataset selections in the New Image Layer and New Timeline Layer dialogs
- Add general and timeline interaction guides to the Help menu
- Move FITS clipping and scaling controls into image-layer options, with SAMP settings supplied through layer `imageParams` instead of the global FITS command

### Timeline and events
- Allow additional HAPI servers to be configured by user in `sources.json`, alongside image API servers
- Allow HAPI timelines to be loaded at full time resolution and significantly improve timeline loading and drawing performance
- Improve SWEK event loading, filtering, display, and related-event handling, with more reliable updates

### Technical
- Document the heliocentric 3D data interface and add a COCONUT conversion example
- Improve JPIP movie download throughput, cache memory handling, cancellation, and JPEG 2000 resource cleanup
- Accelerate Rice-compressed 16-bit FITS decoding
- Expand rendering, WCS, JPIP retrieval and cache restoration, and Callisto decoding regression coverage
- Update bundled libraries
- Various bug fixes, cleanups, and internal refactoring

## JHelioviewer 5.10.0 (pending)

### Display and rendering
- Add annotation color and line-thickness controls, and draw the active annotation thicker instead of forcing it to red (fixes #156)
- Improve thick-line joins, rectangle corners, annotation loops, and FOV outline rendering
- Improve flat-grid stability and grid label formatting
- Adjust trajectory colors for white canvas (fixes #260)
- Add a `New PUNCH Layer` source that loads FITS frames from the PUNCH archive at `umbra.nascom.nasa.gov/punch` (by @GillySpace27)
- Add `RHEF` radial histogram equalizing filter with an Upsilon midtone control (by @GillySpace27)
- Add `RadialWarp` (circular) and `RectWarp` (angle versus solar distance)
  wide-field views with λ-controlled outer-corona compression while keeping
  the solar disk linear (λ = 1 linear, 0 logarithmic, −1 strongest), replacing
  the redundant Polar and LogPolar projections (by @GillySpace27)
- Add grid line color, opacity and width controls to the grid layer (by @GillySpace27)
- Show the application's own icon in the macOS Dock and the Windows taskbar instead of the generic Java icon
- Add `Track CME`: animate the warp lambda so a CACTus CME front stays at a fixed screen radius while the corona rubber-bands around it; engage from a CACTus event dialog or the Track picker, disengage by moving the lambda slider or leaving the warp projections
- Add a SWEK option to extend CACTus CME wedges past the LASCO catalog edge, out to the loaded field of view
- Add a cadence control and a large-download confirmation to the ASPIICS layer dialog
- Add a double-ended radial mask (inner disk and outer corona) to the layer options
- Add a per-layer refresh button to check the PUNCH archive for new frames
- Pin a multi-frame FITS layer to one shared display range so a PUNCH movie does not strobe as each frame auto-normalizes
- Improve FITS WCS interpretation of angular units, including surface maps,
  and full `PCi_j` and `CDi_j` linear transformations
- Add image-layer controls for outer-radius masking and for sector direction and opening
- Improve image canvas positioning and resizing on macOS

### Timeline, events, and UI
- Add a stacked timeline mode with independent vertical scales, scrolling when
  the plots no longer fit vertically, and a control to maximize and restore the
  timeline panel
- Expand HAPI timelines with datasets from multiple catalogs, predefined plots
  from HAPI metadata, and catalog/group browsing in the New Timeline Layer dialog
- Support HAPI-defined bar plots, value-level colors, warning thresholds, and
  switching between multicolor and single-color rendering
- Add frame-count sampling and use the selected sampling setting when adding,
  replacing, and synchronizing image layers
- Add a Movie menu command and `Cmd-R` shortcut to start or stop recording
- Add controls to collapse the sidebar and hide the status bar, the toolbar, or the toolbar text
- Show the original image URI in the Image Information dialog
- Improve HEK event handling by mapping Flare Trigger events to Flare events
  (fixes #105) and fixing CACTus event loading (fixes #190)
- Improve SWEK supplier filtering and configuration, loading, paging, storage,
  cancellation, indexing, and highlight dispatch
- Disable COMESEP event source
- Improve layer-table update/repaint behavior when layer names or metadata change

### Performance and data
- Offload and cache viewpoint orbit-trail preparation, and offload PFSS
  coordinate preparation, from the rendering thread
- Reduce allocations in status panels, grid labels, FITS scaling, time maps, and interpolation paths
- Update bundled libraries, FFmpeg (9.0.1), SPICE kernels, and supporting build tools

### Technical
- Reorganize core packages and simplify application, GUI, event, image, movie, thread, and metadata internals
- Clean up viewpoint position loading, map-scale ownership, FOV shape emission, and SWEK APIs
- Various bug fixes, cleanups, and internal refactoring

# Earlier releases, as JHelioviewer

## JHelioviewer 5.5.0 (2026-06-01)

### Display and rendering
- Add `ARC` WCS projection support
- Add option to zoom multiview panels separately
- Improve multiview layouts, flat-grid density, and grid label sizing
- Improve map projection, annotation, SWEK, and connection rendering performance

### Image loading and data
- Load user color lookup tables from `$HOME/JHelioviewer-SWHV/Settings/user-luts.txt`
- Harden FITS metadata handling, WCS parsing, LUT restoration, BLANK/BZERO/BSCALE handling, and clipping range behavior
- Speed up FITS loading with faster Rice decompression and normalized pixel-conversion lookup tables
- Improve JPIP/J2K robustness, including socket buffering, premature EOF handling, dropped decode callbacks, and resource cleanup
- Improve image-layer loading ownership and asynchronous decode handling

### Application control and integration
- Set IAS as default image data server, remove the automatic setting, and restore the preference in Settings
- Allow server-like headless operation, including full software rendering (see `extra/samp`)
- Expand SAMP support for image load completion and FITS view settings
- Improve startup, crash reporting, uncaught exception routing, and ANGLE diagnostics

### Timeline, events, and UI
- Improve timeline rendering performance with off-EDT polyline building, cached SWEK events, and reduced repaint churn
- Improve SWEK event insertion and association, related-event lookup, timeline cache, and popup ownership
- Reduce Swing coupling in layer options and layer selector updates

### Technical
- Expand GLSL/WCS validation coverage, including SwiftShader and Electron-backed shader checks
- Rework and tighten display/viewpoint/camera internals
- Various profile-driven optimizations, bug fixes, cleanups, and major internal refactoring

## JHelioviewer 5.0 (2026-05-08)

### Display and rendering
- Render through ANGLE using the native backend renderer of each platform (DirectX11, Metal, OpenGL)
- Replace the JOGL-based rendering path with LWJGL/OpenGL ES infrastructure
- Improve line rendering with shader antialiasing during live display (see `docs/line-rendering-sketch.png`)
- Improve text rendering with a fixed SDF glyph atlas
- Improve grid, FOV, SWEK, PFSS, point, and overlay rendering details
- Use MSAA specifically for frame/movie export quality
- Preserve layers across GL/ANGLE context recreation

### Image loading and playback
- Support arbitrary detector-frame masks, including the bundled EUI occulting mask
- Centralize caching and lifetime management of image-buffers. Move decoded image storage to direct/native buffers for GL upload
  and free them promptly on cache eviction (see `docs/image-buffer-cache.md`)
- Avoid extra heap copies for the common unfiltered image decode paths
- Replace serialized JPIP stream caching with compact segment log files
- Disable JPIP disk caching for the rest of the run after persistent-cache write/commit failures

### Application control and integration
- Restructure viewer, playback, recording, and state changes around explicit application commands
- Expose playback, recording, load-state, view, seek, and camera commands through SAMP (see `docs/samp-commands.md`)
- Add completion notifications for command-driven state loads and recordings

### Interaction and UI
- Decouple AWT input events from core application input handling
- Make transient cache paths ASCII-safe on Windows

### Technical
- Update bundled libraries, native rendering libraries, and supporting tools
- Various bug fixes, cleanups, and major internal refactoring

## JHelioviewer 4.8.1 (2026-04-19)

- Make possible to restrict playback range: drag with Option/Alt in frame slider to modify range, drag with Command/Ctrl to move range
- Various bug fixes, cleanups, and significant internal refactoring

## JHelioviewer 4.8.0 (2026-04-01)

### Display and interaction
- Add helioprojective Cartesian (`HPC`) projection mode
- Add "Observer at 1au" viewpoint option
- Add "New Synoptic Layer..." dialog for loading HMI and AIA synchronous synoptic FITS maps from <https://idoc-ssa-prod.ias.u-psud.fr/synopticmaps/s050a/portal/>
- Improve flat-grid rendering, labels, and position readout in non-orthographic modes
- Improve zoom, mouse interaction, and several toolbar/macOS interaction details, including `1:1` sizing in flat modes

### Image and datasets
- Add `AZP` and `ZPN` WCS projections support
- Add `CRL*-CAR` and `CRL*-CEA` WCS surface-map support
- Add more bundled colormaps

### Technical
- Add Astropy-based WCS validation tooling, test data, and documentation (see `docs/wcs-validation`)
- Various bug fixes, cleanups, and internal refactoring

### Caveats
- Display of heliospheric imaging data in `Orthographic` mode may not be ideal
- `HPC` mode is fundamentally linked to the observer viewpoint, the general Viewpoint functionality of JHV is not supported
- `CAR` and `CEA` datasets are supported only for `Latitudinal` and `Orthographic` modes

## JHelioviewer 4.7.7 (2026-03-03)

- Various bug fixes and performance improvements

## JHelioviewer 4.7.6 (2026-02-20)

- Improve display of events
- Improve startup time
- Various bug fixes and stability improvements

## JHelioviewer 4.7.5 (2026-02-10)

- Various bug fixes and stability improvements

## JHelioviewer 4.7.4 (2026-02-05)

- Make strength of radial enhancement configurable
- Add ability to manually set the FITS data clipping range and to adjust the ZScale contrast
- Load user SPICE kernels from `$HOME/JHelioviewer-SWHV/kernels`
- Load user server settings from `$HOME/JHelioviewer-SWHV/Settings/sources.json`
- Draw light timeline panel for light UI theme

## JHelioviewer 4.7.3 (2025-07-01)

- Improve performance on ARM Macs
- Add a light color UI theme
- Allow adjustment of image pointing
- Apply PV2_1 distortion for AZP and ZPN projections
- CCOR-1 dataset available from GSFC server

## JHelioviewer 4.7.2 (2025-06-11)

- Add option of ZScale clipping algorithm for FITS data
- Add logarithmic scaling for FITS data
- Add a subtle dither to reduce color banding of smooth gradient image data

## JHelioviewer 4.7.1 (2025-03-12)

- Add wavelet-optimized whitening (WOW, <https://doi.org/10.1051/0004-6361/202245345>) image enhancement
- Adjust the parameters of MGN image enhancement to bring it closer to WOW results

## JHelioviewer 4.7 (2024-07-17)

- Load timelines from new HAPI ROB server
- Support RHESSI datasets
- Add menu item to reload the list of datasets
- Allow to copy timestamp from image layer
- Switch to Java 21

## JHelioviewer 4.6.4 (2024-05-06)

- Attempt to detect image file formats and reduce dependency on file names extensions
- Allow loading of images by pasting files or their locations
- Use the possible colormap information from PNG files
- Switch to JetBrains Runtime; correct pixel factor for Linux HiDPI

## JHelioviewer 4.6.3 (2024-04-22)

- Make possible to adjust the FITS pixel conversion gamma parameter. Offer an alternative conversion controlled by beta. Use menu View -> FITS Settings
- Improve the metadata of the exported movies

## JHelioviewer 4.6.2 (2024-03-21)

- Fix Windows image canvas size bug
- Load zip files of images
- No need to restart after changing global image display settings

## JHelioviewer 4.6.1 (2024-02-08)

- Fix colormap bug

## JHelioviewer 4.6 (2024-02-07)

- New ROB server

## JHelioviewer 4.5.5 (2023-11-20)

- Avert a potential crash related to external screens

## JHelioviewer 4.5.4 (2023-11-20)

- Load PHI, Metis and SoloHI datasets from SOAR

## JHelioviewer 4.5.3 (2023-11-14)

- Add image inner masking
- Allow loading GONG images from all servers
- Set default image server by computer IP location (IAS for Europe, GSFC for rest of the world)

## JHelioviewer 4.5.2 (2023-08-14)

- Add line annotation
- Make Connection layer visible in released versions

## JHelioviewer 4.5.1 (2023-06-19)

- Toolbar button for automatic image layers refresh to current data every 15 minutes
- Allow loading IRIS SJI images from servers
- Ability to query SOAR by SOOP

## JHelioviewer 4.5 (2023-05-10)

- Capability for SSL connection to JPIP movie streaming server, required for GSFC server
- Up to six layers in multiview

## JHelioviewer 4.4.2 (2023-04-13)

- Allow loading of SOLO/EUI and GOES-R/SUVI images from all servers

## JHelioviewer 4.4.1 (2023-03-10)

- Updates and bugfixes

## JHelioviewer 4.4 (2022-12-20)

- Switch to Java 19
- Add macOS ARM64 (Apple Silicon) as supported computer architecture

## JHelioviewer 4.3.3 (2022-10-19)

- Improve metadata display to include comments and history
- Add toolbar menu to rotate view 90˚ around the axes
- Delay timelines in terms of time and not propagation speed

## JHelioviewer 4.3.2 (2022-05-11)

- Linux: switch to OpenJRE, GNOME HiDPI users will need to pass the pixel factor as argument at program start, e.g., `jhelioviewer -J-Dsun.java2d.uiScale=2.0`
- Add more export resolutions
- Load VOTable from SOAR
- Add menu option to show the current log
- Always playback at high resolution

## JHelioviewer 4.3.1 (2022-01-18)

- Windows: split program directory:
    - Cache and Downloads to `C:\Users\$USER\AppData\Local\Temp\JHelioviewer-SWHV\`
    - Exports and rest to `C:\Users\$USER\JHelioviewer-SWHV\`

## JHelioviewer 4.3 (2022-01-14)

- Overhaul logging system and remove log4j
- Switch to a dark theme
- Windows: move program directory to `C:\Users\$USER\AppData\Local\Temp\JHelioviewer-SWHV\` for better compatibility with non-ASCII user names

## JHelioviewer 4.2 (2021-12-10)

- Load EUI, MAG and SWA datasets from SOAR
- Add CDF file format support
- Allow drag'n'drop of directories
- Add preference option to adjust the image timestamp to be:
    - observed time minus light time from Sun center
    - observed time minus light time from Sun center plus light time to Earth

## JHelioviewer 4.1.1 (2021-10-30)

- Use SOLO heliospheric reference frames

## JHelioviewer 4.1 (2021-10-29)

- Indicate diameter of circle annotation
- Indicate height above sphere of loop annotation top
- Indicate pixel coordinates of the decoded image under the mouse pointer
- Add ESAC as source server
- Add preference option to playback at high resolution
- Double-click to reset sliders to default
- Add toolbar button to reset camera axis
- Allow playback without image layers loaded (within selected time interval)
- Switch to Java 17

## JHelioviewer 4.0.2 (2021-06-11)

- Add multi-scale Gaussian normalization (MGN, <https://arxiv.org/abs/1403.6613>) image enhancement

## JHelioviewer 4.0.1 (2021-05-31)

- Load SOLO/EUI, GOES-R/SUVI images from ROB server
- Allow to sync the current image layer time interval to the other layers
- Allow drag'n'drop of image files
- Use FlatLaf look'n'feel
- Bug fixes

## JHelioviewer 4.0 (2021-03-29)

### Technical
- Switch from NewtCanvasAWT to GLCanvas (full screen is lost)
- Switch to OpenGL 3.3
- Switch to Java 11
- Rework handling of threads throughout the program
- Use install4j for packaging installation
- Separate native libraries bundling per operating system
- Change video export to use FFmpeg and disk buffering
- Support pixel scale (HiDPI) in Windows 10 ([#75](<https://github.com/Helioviewer-Project/JHelioviewer-SWHV/issues/75>),[#76](<https://github.com/Helioviewer-Project/JHelioviewer-SWHV/issues/76>))
- Support pixel scale (HiDPI) in Linux
- Support fractional pixel scale

### User interface
- Move plugins options to preferences
- Non-modal annotations (use shift+click), add loop annotation
- Simplify datetime selection and use NLP for input time parsing
- Support setting playback speed in time period per second
- Allow customization of grid type in latitudinal projection ([#99](<https://github.com/Helioviewer-Project/JHelioviewer-SWHV/issues/99>))
- Add preference setting for several video export qualities of H.264 and H.265, as well as series of PNGs ([#26](<https://github.com/Helioviewer-Project/JHelioviewer-SWHV/issues/26>),[#44](<https://github.com/Helioviewer-Project/JHelioviewer-SWHV/issues/44>),[#45](<https://github.com/Helioviewer-Project/JHelioviewer-SWHV/issues/45>))
- Add white background view option
- Allow setting a state file to load at start-up

### Datasets
- Play sequence of files as movie ([#119](<https://github.com/Helioviewer-Project/JHelioviewer-SWHV/issues/119>))
- Incorporate SPICE and use it for input [time parsing](<https://naif.jpl.nasa.gov/pub/naif/toolkit_docs/C/cspice/str2et_c.html>) and position calculations for planets
- Use SPICE for the calculations of internal reference frames
- Draw spiral in heliosphere through the trajectory of the highlighted object
- Draw field-of-views of some SOLO, STEREO-A, SDO, and PROBA-2 remote sensing instruments with ability to "off-point"; draw borders of visible hemisphere, center meridian, and the great circle perpendicular on the central meridian
- Optionally distort displayed images according to solar differential rotation (Snodgrass, magnetic features)
- Read Helioviewer metadata from JPG and PNG files
- Load sequences of files as movie from the "jhv.load.image" SAMP message, example at <https://github.com/Helioviewer-Project/samp4jhv/blob/master/examples/python/samp_multi.py>
- Update AIA degradation correction
- Support IRIS SJI
- Support KCor dataset ([#114](<https://github.com/Helioviewer-Project/JHelioviewer-SWHV/issues/114>))
- Support Solar Orbiter remote sensing datasets (EUI, PHI, Metis, SoloHI)
- Support Hi-C 1 and 2.1 datasets
- Support GOES-R/SUVI datasets
