# The command registry

One list of what HelioFITS Studio can do, written once and read by everything that needs it: the
menus, Help > Search Controls (Cmd-K), the guided tours, the Tip of the Day, and, later, an MCP
server, an API or a command line. Nothing else keeps a list of its own.

## The pieces

| Piece | Where | What it holds |
|---|---|---|
| `ActionCatalog` | `gui/ActionCatalog.java` | one Swing Action per menu item or toolbar command, under a stable id (`docs/actions.md`) |
| `CommandRegistry` | `gui/registry/` | a `CommandSpec` per command: id, description, effect, input and output JSON Schema, handler. Built from every catalogued action (no arguments) plus the commands that take arguments |
| `Dispatch.invoke(id, args)` | `gui/registry/Dispatch.java` | the one way to run a command by id: checks the id, the schema and that the command is enabled, runs the handler on the event thread, answers with a `Result` and never throws |
| `ControlRegistry` | `gui/registry/ControlRegistry.java` | for each command and control: title, place, tooltip, shortcut, doc link, the tours and tips that mention it |
| `resources/data/controls.json` | controls that are not commands (a toolbar toggle, a sidebar section) | id, title, where, words, reveal, doc |
| `docs/commands.json` | generated | the registry as an MCP tools list (`name`, `description`, `inputSchema`, `outputSchema`, `annotations`, `x-effect`) |

The tooltips, tours and tips stay where they are (`docs/tips-and-tooltips.md`); the registry derives
from them and does not copy them.

## Effects

`read` changes nothing. `write` changes the scene or a setting and can be repeated or undone.
`destructive` discards work or data, so a front end asks first. `ui` only opens or shows part of
the interface. Every catalogued action is named in `CommandRegistry.EFFECTS` or `CommandRegistry.UI_ONLY`;
`RegistryCheck` fails on one that is in neither, and at run time an unclassified one is treated as
`write`, never as harmless. The tables are a judgement, made once; review them when a command is added.

## Adding a command

- A menu item or toolbar command with no arguments: add its `put(...)` line in `ActionCatalog` as
  before. It is a command automatically; add it to `EFFECTS` if it is not `ui`.
- A command with arguments, or one that reads: add one `add(new CommandSpec(...))` in
  `CommandRegistry`. Call `Commands`, the layer the SAMP handlers use, so a bad value is rejected the
  same way on every path. Throw `IllegalArgumentException` for a value the schema cannot express.
- A control that is not a command: add it to `controls.json` and give the component a literal
  `setName` (ControlSearchCheck requires both).

Then regenerate the manifest and commit it:

```
xvfb-run -a java --enable-preview -cp "bin:resources:$(find lib -name '*.jar' | tr '\n' ':')" \
    org.helioviewer.jhv.gui.registry.CommandRegistry docs/commands.json
```

`RegistryCheck` fails when `docs/commands.json` is out of date, when a catalogued action is not a
command, and when a call is not refused for a bad argument. Ids are API: never rename one.

## Data commands

`DataCommands` (`gui/registry/`) holds the commands a notebook, the `pyheliofits` Python package or the
`heliofits-mcp` server needs to do a task rather than press a menu item. They are registered like
any other parameterised command, so `docs/commands.json` carries their schemas and the Python side
reads that file; the Java registry is the source, the Python package follows it.

| Command | Effect | What it does |
|---|---|---|
| `layerAdd` | write | Adds an image layer: `source` `jp2` (Helioviewer, `dataset` plus `observatory` as the server lists them, optional `cadence_s`) or `fits-library` (a HelioFITS Core dataset key or uid), over `start` to `end`. Answers when every frame is loaded (`wait`: `all`, `first` or `none`) with `layer_id`, `frames`, `name`. |
| `layerList` | read | Every image layer: `layer_id`, `name`, `frames`, `loading`, `active`, `source`, `filter`, `chain`, `start`, `end`, `frame`. |
| `layerRemove` | destructive | Removes a layer. |
| `layerReload` | write | Reads a layer's frames again; a FITS library layer queries the cache afresh, so files added since are picked up. A jp2 layer streams and is refused. |
| `filterSet` | write | Sets a layer's `filter` (`none`, `mgn`, `wow`, `rhef`), a `chain` of further filters applied in series (a list of `{filter, strength}`, strength 0 to 1, at most 3 filters in all; `[]` clears it) and `params`, the image parameters by the names a saved session uses (`gamma`, `clippingMin`, `plane`, ...). |
| `viewSet` | write | `projection`, `zoom` (a factor), `warp_lambda`, `tracking`, `show_corona`, `differential_rotation`, `multiview`, `render_3d` (Render in 3D, T), `jhv_scale` (the Projection palette's JHelioviewer scale: the disk at 1 over the field radius and the field out to the corner of the widest layer; with a wide field such as PUNCH the solar disk becomes very small), `auto_refresh` (the toolbar's Refresh), `crop_rsun` (the Projection palette's Crop: an outer radius above 1 solar radius, or `auto` for the whole field; takes the crop back from CME tracking, as the slider does), and the palette's `disk_scale`, `surface_model`, `surface_from_image`, `each_observer` and `observer_sky`. |
| `viewGet` | read | The same, as it stands. |
| `frameGet` | read | Writes one FITS frame's decoded values (before any colour table) as an hf-decode-dump/1 document (`DecodeDump`, the form the sunpy parity test reads) and answers its path. |
| `previewRender` | read | Renders the scene as an export would, to a PNG in the cache's `Previews` folder, at `long_side` pixels. |
| `exportStill` | write | Exports the frame on screen as a PNG to `path`, with its processing record beside it. |
| `exportMovie` | write | Exports the frames to `path`, in the format the settings choose: `output` `loop` or `swing` (forward, then back to the first frame), `repeat` `once` (answers with the file) or `until_stopped` (answers at once; `recordStop` ends it and answers with the file), `fps`, `long_side`, `aspect`. The person's playback mode and rate are put back after. |
| `playbackGet`, `playbackSet` | read, write | The Play row of the Playback and Recording pane: `speed` and `speed_unit`, `advance_mode` (`loop`, `stop`, `swing`), `clock`, the trimmed range `first_frame` to `last_frame`, and `playing`. |
| `firstFrame`, `lastFrame` | write | Home and End on the canvas. |
| `recordingGet`, `recordingSet` | read, write | The pane's recording rows, set through its own controls so they show the change and keep it: `mode` (`one_loop`, `unlimited`, `screenshot`), `aspect`, `long_side`, `preset`, `format`, `chroma`, `depth` (a combination the format cannot carry is refused), `all_intra`, `include_timelines`, `bundle_data`, `live_changes`, `canvas_at_size`, `show_frame`. Refused while recording. |
| `exportPresetSave`, `exportPresetDelete` | write, destructive | The Preset menu's Save and Delete, without their questions; a built-in preset cannot be deleted. |
| `recordStop` | write | Stops the recording in progress; refused when there is none. |
| `toolSet` | write | The toolbar's Pan, Rotate and Axis tools. |
| `cameraTurn`, `cameraPan` | write | W A S D Q E held on the canvas (degrees of pitch, yaw, roll; 3D views and Observer Sky), and a pan by screen pixels. Refused while recording unless Record live changes is on. |
| `annotationSet` | write | The Annotation palette: the shape Shift-drag draws, its colour and thickness. |
| `layerShow` | write | Any layer's checkbox in the sidebar, by the name it shows. |
| `layerMaster` | write | An image layer's master radio in the sidebar, by `layer_id`: the movie and its export step by that layer. Answers with its `layerList` entry. |
| `simplifiedSet` | write | What the Simplified interface hides, as the Keybindings Manager's Hide column: `hide`, `show` and `reset` take command ids (or, for a control with no command, its id in controls.json), `quiet` leaves out the + rows, Advanced menus and hidden buttons in More as well. Answers with everything it hides (`hidden`). An id with no menu item, button, section or row of its own, or one that always stays, is refused and nothing is changed. |
| `displaySet` | write | The View menu's switches, each also a command of its own that turns it over (`toggleDither` and so on), and the HDR brightness, mapping, knee and in-range. |
| `restoreScaling` | write | `/` on the canvas: zoom, warp and crop back as last loaded or saved. |
| `layerAddPunch` | write | Adds a PUNCH layer from the public archive, as New PUNCH Layer does: `level` (`1`, `2`, `3`, `Q`), `product` (`PAM`, `CAM`, `PTM`, ...), `start`, `end`, `version` (`v0m` or `latest`, never a mix), `cadence_s`. The layer keeps its query and gets one shared display range. |
| `layerOpenFiles` | write | Opens files on this computer as one layer, as Open Image Layer does: `paths`, each a file or a folder whose FITS and JPEG 2000 files are opened in name order. |
| `cmeList` | read | The CACTus CMEs in the loaded movie's range, as the Track CME palette lists them (`onset`, `speed_km_s`, `width_deg`, `position_angle_deg`); turns CACTus on if it is off and waits up to `wait_s` for the download. `complete` is false when it stopped waiting. |
| `cmeTrack` | write | Tracks a CME as the palette's Track buttons do: jumps to its onset, switches to Helioradial and animates the radial scaling (`mode` `warp`, the Box-Cox lambda, or `crop`, the outer radius) so the front holds still on screen. `mode` `pin` moves the view with the front instead, at the zoom in use and with no warp: it keeps the frame, the projection and the place on screen when the front is in the field, on screen and the projection is linear, and otherwise jumps to the onset, switches to Orthographic and centres it. A catalogued CME by `onset` (nearest within 30 minutes; add `position_angle_deg` to choose among CMEs CACTus lists at one onset), or one's own with `onset`, `speed_km_s` and `position_angle_deg`. `measure` takes those as a first guess only and follows the front measured in the frames, as `cmeMeasure`; the timelines plot the guess dotted and the measured heights as points. |
| `cmeMeasure` | write | Measures a CME's front in each frame of the visible coronagraph layers whose frames are FITS files on this computer, from a first guess: a catalogued CME by `onset`, one's own `onset`, `speed_km_s` and `position_angle_deg`, or the path of a `cmeFronts` circle by name (`front`). In each frame the front is the outer end of the highest solid stretch, near the guess, brighter than the frames before it by `sigma` (default 3) times their scatter, within `half_width_deg` (default 7) of the angle. Frames where nothing stands out give no point, and the track ends where it stops advancing. Adds the front as a circle and plots its points and path in the timelines. Heights are plane-of-sky, not 3-D distances; a faint front's speed can depend strongly on `sigma`, so try two. |
| `animate` | write | Makes settings change with the movie's time, as a slider's Animate does, on screen and in `exportMovie` alike. `tracks` replaces them all (`[]` clears them, left out it only reads): each has a `param` (`display.warpOuterRadius` is the crop; a layer's `opacity` and the like take a `layer_id`) and `keys` of `time`, `value` and `interp` (`linear`, `smooth` or `hold`). |
| `cmeFronts` | write | Draws the tracking circle, named, on any number of CMEs in the Helioradial views, while the view follows only the one `cmeTrack` follows. `fronts` replaces the list (`[]` clears it, left out it is only read): each has a `name`, a `position_angle_deg`, and either `onset` with `speed_km_s` (out from 2.4 solar radii, as `cmeTrack`) or `heights`, measured points of `time` and `rsun`. `selected` plots a front's plane-of-sky height against time in the timeline panel, as clicking inside its circle does. `from` and `until` limit when a circle is shown, and `label` false leaves its name off. `first_guess` (`onset`, `speed_km_s`), which measuring a tracked CME sets, is plotted dotted, with the measured points alone beside it. A front past the edge of the field is not drawn. Needs the SWEK Events layer on. |
| `cometList` | read | The catalogued comets (JPL) that cross the loaded field in the loaded range, as the Track Comet palette lists them. |
| `cometTrack` | write | Tracks a comet by `designation` along its ephemeris, as the palette does. `mode` as for `cmeTrack`. |
| `trackStop` | write | Stops tracking; `restore` puts lambda, the crop and a pinned view back as they were, as the palette's Cancel does. |
| `trackGet` | read | Whether something is tracked, the `mode`, and the front's `front_rsun` and `position_angle_deg`. |

A layer's `layer_id` is a small integer given when a data command first sees the layer; it is not
stable across runs. Loads and exports answer when they are done: the handler returns a
`Dispatch.Deferred` and the caller's thread (never the event thread) waits for it, up to
`Dispatch.DEFERRED_TIMEOUT_S`. Exports go through `ExportMovie.startSized`, so the person's own
recording size and format are read, never written.

Not built: a filter's own parameters (MGN, WOW and RHEF have none exposed yet), a frame range on
`exportMovie` (the trimmed range applies; `playbackSet` `first_frame` and `last_frame` set it), `frameGet` for a jp2 layer (it decodes FITS files on this computer), and
SOAR, ASPIICS or synoptic sources (load those from the FITS library).

### Which dialogs have a command (reconciled 2026-12-04)

Every `UI_ONLY` command opens a dialog or a palette and takes no arguments, so a script cannot finish
what the dialog starts. This is each one's standing. A row moves when its twin lands.

| Dialog or palette | Scriptable twin |
|---|---|
| `findCmes` (Track CME) | `cmeList`, `cmeTrack`, `trackStop`, `trackGet` |
| `findComets` (Track Comet) | `cometList`, `cometTrack`, `trackStop`, `trackGet` |
| `newPunchLayer` | `layerAddPunch` |
| `openImageLayer` | `layerOpenFiles` |
| `newJp2Layer` | `layerAdd` with `source` `jp2` |
| `openSession` (destructive, no arguments) | `sessionLoad` |
| `newSoarLayer`, `newAspiicsLayer`, `newSynopticLayer` | none yet; their files load through the FITS library or `layerOpenFiles` |
| `newPointCloudLayer`, `openModel`, `modelManager` | none yet |
| `study`, `studySaveView` | none yet |
| `newFromTemplate`, `saveAsTemplate`, `templates` | none yet; `sessionLoad` opens a saved session |
| `cacheManager` (import into the FITS library) | none yet; `layerOpenFiles` opens files without importing them |
| `openExportRecord` | none in Studio; HelioFITS Core's `record show` reads an `.hfrec` |
| `identifyFindBody` | `identifyLocate` |
| `savePreferences`, `loadPreferences` | none yet |
| `sdoCutout`, `openUserManual`, `openChangeLog`, `reportBug`, `sendFeedback`, `checkForUpdates` | not needed: they open a browser page or a form |
| Tours, `takeTour`, `welcome`, `tipOfTheDay`, `searchControls`, `keyboardShortcuts`, `interactionGuide`, `timelineInteraction` | not needed: teaching the interface |
| `showLog`, `liveLog`, `reportClippedControls`, `reportMissingTooltips` | not needed: the log is a file |
| `show*`, `fold*`, `toggle*Sidebar`, `toggleTimeline`, `toggleToolbar*`, `toggleStatusBar`, `interfaceScale*`, `displaySettings`, `present`, `window*`, `newWindow` | not needed: window layout |
| `taskManager`, `activityWindow`, `timelineManager`, `toolbarManager`, `themeManager`, `keybindingsManager`, `hiddenControls`, `datasetFolders`, `openExportsFolder` | not needed: managers and folders a person browses (`ActivityCommands` reads activity) |

`cameraPan` moves the view by screen pixels; there is no command to centre it on a point. Tracking
(`cmeTrack`, `cometTrack`) does the following that a pan would otherwise stand in for: `warp` and `crop`
hold a target's radius, `pin` pans with it in radius and angle. A `cameraPan` while something is pinned
moves the place it is held at.

`GuiApiParityCheck` holds the GUI and this list together: every catalogued action, every canvas key
and every listener on a control in `src/` must reach a command (a `// api: <command>.<argument>`
marker beside it, or `// api: none: <why>` for one that is not a user action). The controls not yet
reachable are counted per file in its `BACKLOG`, which it prints on every run.

## The local API

`LocalApi` (`io/api/`, `docs/local-api.md`) is the transport: the registry over HTTP on
127.0.0.1, JSON-RPC 2.0, a token per run in `~/HFStudio/api.json`. Off by default; Settings >
General switches it on, and a second switch (on by default) puts every `destructive` command to the
person in a dialog before it runs. The front ends are thin: `commands.list` is `docs/commands.json`
live, `commands.invoke` is `Dispatch.invoke`. They add no verbs. SAMP remains for the Core and the
Swift app; an MCP server inside Studio is not built (the `heliofits-mcp` process talks to this API).

The menu items and toolbar buttons still call their Swing Action directly, because Swing owns that
call. They run the same Action object the registry's handler runs.

## Keybindings

`KeyBindings` (`gui/registry/`) keeps the keybinding of every catalogued command: the default is the
`ACCELERATOR_KEY` its Action states, the person's own is the setting `keys.<command id>`. Empty is
the default, `none` is deliberately unbound, anything else is a keystroke as
`KeyStroke.getKeyStroke(String)` reads it with `menu` for the platform's menu key (Cmd on a Mac,
Ctrl elsewhere), so a settings file moved between computers keeps its meaning. A change is applied by
setting the Action's accelerator, which the menu items follow, so nothing restarts.

Rules, so a keybinding cannot break something else: it must carry Ctrl, Alt or Cmd/Meta, or be a
function key (a bare letter would shadow J, K, L, I, O and the arrow keys the canvas and time slider
handle themselves); it cannot be another command's; it cannot be one the system or text editing owns
(`KeyBindings.RESERVED_*`). Settings > Keybindings (`KeybindingsPanel`) is the table. The keys a focused
control handles itself are not commands and stay fixed.

Not built: pressing the new shortcut to record it (on a Mac the menu bar can take the combination
before the dialog sees it, so recording Cmd+Q would quit; the dialog uses modifier boxes and a key
list instead), import and export of a bindings file, and a build failure when an Action is added
with an accelerator but no catalog id (not checked today).
