# Simplified, Advanced and Beta

How much of the interface is on screen. Two switches that do not touch each other:

- **Simplified or Advanced.** Advanced is every control where it has always been. Simplified tucks the
  least-used ones away, each at most three clicks from the opening window.
- **Beta features, on or off.** Off, an unfinished feature is not on screen at all. On, it shows in its
  own place marked "(beta)", and a Beta menu before Help lists every one.

Both only show and hide. No command, saved scene, export or API call behaves differently in any mode.

The code is `gui/InterfaceMode.java` (the switches and the lists), `gui/component/MenuModes.java`,
`MorePanels.java` and `MoreSettings.java` (menus, sidebar sections, rows) and
`gui/status/InterfaceModeChip.java` (the footer). The lists are data:
[`resources/data/interface-mode.json`](../resources/data/interface-mode.json). `InterfaceModeCheck`
makes the clicks on the real window.

## Where the switches are

| Switch | Menu | Also |
|---|---|---|
| Simplified Interface | View | the footer, Search Controls, a key of your own (Settings > Keybindings) |
| Show Beta Features | Help | the same three |
| Quiet Simplified Interface | none | the footer, Settings > Keybindings, Search Controls, a key of your own |

The footer always says which interface this is: Simplified, Advanced, and " + Beta" after either. A click
on it lists the choices, so everything is two clicks away from anywhere. A switch is also said once, for a
moment, on the picture.

An installation that has settings stays in Advanced with beta off: nothing moves under anybody. A new
installation starts in Simplified.

## The rules

1. **Nothing is removed, only placed.** Each thing goes one step further along the path it was already on:
   - a menu item, to **Advanced** at the foot of the same menu;
   - a toolbar button, to **More**;
   - a sidebar section, to the **+ N more panels** row at the foot of its sidebar;
   - a row in a panel, behind that panel's **+ N more settings** row.
2. **Never more than three clicks**, unless the person asked for quiet (below). Counted from the opening window with the section folded; the third click
   is on the control itself or, for a list of choices, the one that opens the list. A control that cannot
   meet that is not tucked away.
3. **A control in use is never hidden.** Anything away from its usual setting stays on screen, whoever
   changed it: a click, a scene, a script. A picture must not depend on a setting nobody can see. It stays
   until the next switch, so nothing vanishes while a slider passes its default. An older session opens with a few
   settings as they were when it was saved (Pixels, for one), and those rows show for its layers.
4. **What you open stays open.** A ticked panel and an opened "more settings" row are there at the next
   launch. What a tour, a search or a toolbar button brings out goes again at the next launch or switch.
5. **The layout is yours.** Simplified filters what is drawn and writes nothing over the stored toolbar,
   sidebars and folds, so Advanced comes back exactly as it was.
6. **Beta is normally for what has not been in a release.** The whole-movie filters are one Gilly chose:
   earlier versions had them, so the changelog says where they went, a layer that has one keeps showing it, and
   searching for one finds Show Beta Features.

## Your own choice of what is hidden

Gilly asked for this on Dec 30, 2026: hide the controls you will never use, and bring them back when you need them.

- **Settings > Keybindings has a column, Hide in Simplified.** A tick is for one thing, wherever it shows: a command's menu item, its
  toolbar button, the sidebar section it opens and its row in a panel (`InterfaceMode.commandOf` and `commandOfPanel` pair those whose
  names differ). A command with none of them has no box.
- **Everything the program hides is in that table.** Most of it is a command. The rows and buttons that no single key press suits are
  listed for their box all the same (see "One key, or none" below).
- **Only what you change is stored**, one setting for each (`hide.<id>`), so a later version's list still applies to
  everything you never touched. Reset and Reset All clear them, and Global Preferences carries them.
- **Rule 3 holds for a switch you hide.** It is hidden in the state it has at that moment and comes back when that changes.
- **Six commands have no box**, because they are the ways back: Simplified Interface, Show Beta Features, Quiet Simplified
  Interface, Hidden Controls, Keybindings Manager and Search Controls. A stored value for one is not read.
- **Beta is separate.** A beta feature is not on screen while beta is off, whatever its tick says.

**Quiet** is one more setting, off as shipped, for Simplified only. It leaves out what leads to the hidden controls: the
"+ N more settings" and "+ N more panels" rows, the Advanced submenus, and the hidden buttons in More and in the Tools menu. A
menu with nothing left in it goes too. More stays while it holds a button you put there or one the window is too narrow for.
The three-click rule cannot hold then, so the rule is that everything has a way back that is always on screen:

- the footer's **Hidden controls...** opens the Keybindings Manager with only the hidden commands listed; the third click unticks one;
- the footer's Advanced or Quiet entry brings back everything at once, in two clicks;
- Search Controls runs a hidden command, and points at a hidden button after putting it on the bar.

A command that is on no menu, now or ever, has no menu to run its keyboard shortcut, so `CommandKeys` runs those (`MenuModes.offScreen`),
after the control with the keyboard has had its turn, as a menu bar would.

### One key, or none

Gilly asked on Dec 30, 2026 that every setting could be bound to a key, driven by the API or hidden, and, for what does not suit a key, that
it be "set Y to X%" or marked N/A. What a key does follows from the control (`gui/SettingCommands.java`):

| Control | A press |
|---|---|
| A tick box or an on/off button | turns it over: `toggleDither`, `toggleObserverSky` |
| A short list | takes the next choice, round and round: `nextSurface`, `nextHdrKnee` |
| A section, a palette, a dialog, a pointer tool | opens or chooses it: `showCompare`, `toolAxis` |
| A slider, a long list, a row of several controls | nothing by itself. **Set a Value...** makes a key for one value, as many as you like: Set Blend to 50%, Set Blend to 100% (`gui/registry/SetValues.java`) |
| What is left | N/A, greyed, with the reason in its tooltip |

N/A is three things: Rotate View 90° (it opens a menu of three turns, each a command with a key of its own), a layer's Fourier row (it opens
Filters, which has a key) and HDR Canvas (it takes effect at the next start, so a press would seem to do nothing).

- No new default key: each starts with none, and nothing that had one lost it.
- A press says on the picture what it did, or why it could not, because its control may be hidden, folded or on another tab.
- A Set to key is nothing but its keybinding (`keys.set.<setting>.<value>`), so Global Preferences carries it. Remove takes it out, and so does
  Reset All with keybindings ticked. The value is held to the same range as the command a script would use; a layer's settings go to the active layer.
- A new row in a panel needs an id for its tick: its command, or a control in `controls.json` with `noKey` (the reason) and, where a
  value can be set, `setValue`.

## What Simplified tucks away

Menus, each item in **Advanced** at the foot of its own menu:

| Menu | Items |
|---|---|
| File | Show Dataset Folders, Set Current Session as Default, Clear Default Session, Save Global Preferences, Load Global Preferences, Reload Datasets Listings, Copy Provenance, Open Export Record, Upgrade Sidecars in Folder |
| View | Zoom Timeline to Fit, Reset View Axis, Tracking, Differential Rotation, Corona, Reset View for New Layers, Separate Multiview Zoom, Zoom to Fit New Layers in Multiview, Show Toolbar Text, Identify Tooltip, Identify Stars, Show Clipped Pixels, Show Pixel Density, Dither Colour Banding, HDR Canvas, HDR Brightness, HDR Mapping, HDR Knee |
| Layers | New Point Cloud Layer, Open Model Layer |
| Movie | Save View to Study, Skip This Frame and Restore Skipped Frames (only with beta on) |
| Managers | Study, Timeline, 3D Model, Task, Activity |
| Help | Timeline Interaction, Show Log, Live Log (on a Mac it is in the Window menu, and so in the Advanced of that menu), Report Clipped Controls, Report Controls Without Tooltips |

Edit and Tools are as they were. Tools lists every toolbar button, except with quiet on.

Toolbar, in **More**: Actual Size, Reset Axis, Axis, Rotate 90, Track, Differential, Corona, HDR, Grid,
Compare, Pizza, Identify, Refresh, SDO Cutout, SAMP. (One that was already off the bar stays off it.)

Sidebars, in **+ N more panels**: 3D Scene, HDR, Grid, Track comet, Compare, Pizza, Identify.

Panels, behind **+ N more settings**:

| Panel | Rows |
|---|---|
| Playback and Recording | Clock; Format, Pixels, keyframes and the Timelines strip; Bundle source data with export; Record live changes |
| Image Layers, a layer's options | Spacecraft; Outside; Blend; Pixels (only with beta on); Channels; Fourier (only with beta on); FITS clipping and scaling |
| Projection | Surface; Surface from; Disk; Each image at its observer; Observer sky |

### Calls that could go either way

- **Geometry (mask, sector, slit, alignment) stays.** Folded, it is one line, and its Alignment sliders
  would be the fourth click behind a "more settings" row.
- **FITS clipping and Channels go**, though they change what is drawn: they start right for almost
  everyone, and rule 3 keeps them in sight for the layer where they are not.
- **Levels, contrast, sharpen, difference and the filter stay**: they are what the program is for.
- **Track CME, Filters and Annotation stay; Compare, Pizza, Identify and Track comet go.** The second group is
  used for one task at a time, and its buttons are in More.
- **The Grid panel goes, the grid does not**: G, View > Show or Hide Grid and its row in Overlays stay.
- **Timeline Layers and the event knowledgebase stay.** Both are one folded line that a new user looks for.
- **The Settings dialog is unchanged.** It is already out of the way, and hiding a preference twice helps nobody.

## Beta features

Gilly chose the first two, and that what was never tried in practice goes here, which brings the next two and the TIFF series. The others are proposed:

| Feature | Where | Why it is on the list |
|---|---|---|
| Whole-movie filters | Filters, "Whole movie", and a layer's Fourier row | Slow on a large movie, and the velocity filters ring at sharp band edges (issue 14) |
| Pixel sampling: block mean or nearest, block size, Footprint | A layer's Pixels row | Gilly's choice. The setting hides, not the drawing: layers are drawn by block mean with Footprint, as shipped |
| Time-Height Map, Measure Region | Layers menu | New since 0.9.4, and the pull requests record no use by hand (#417, #418) |
| Skip This Frame, Restore Skipped Frames | Movie menu | New since 0.9.4, and the pull request says it was not seen on screen (#416). Restore shows while any frame is skipped |
| Measure a CME's front | Track CME, "Measure the front" | New since 0.9.4, and still being corrected |
| TIFF series | Playback and Recording, the last choice under Format | New since 0.9.4, and no real export with it is on record (#427). It shows while it is the chosen format |
| JHelioviewer scale | Projection | New since 0.9.4, and with a wide field the disk nearly vanishes |

To put a feature in beta: give its control a name, list it in `resources/data/controls.json` with a `reveal`,
add it to `beta` in `interface-mode.json`, and hold the control with
`MoreSettings.beta(inUse, control)`, `betaPart` for a panel of controls, or `betaChoice` for the last choice of a list. For a menu item, list its command id in `beta` and add it with `betaItem` in
`MenuBar`. To release it: take out the two last lines.

## How this differs from what was asked

- **One word each for two different things.** "Beta" is about how finished a feature is and "advanced" about
  how often a control is used. A finished control can be rarely used, so they are separate switches.
- **Beta controls are not moved into the Beta menu.** A menu cannot hold a slider or a panel, and a feature
  should be tried where it will live. The Beta menu lists each feature and takes you to its control.
- **No third "normal" mode.** Simplified and Advanced are enough, because rule 3 and rule 4 make Simplified fit
  each person as they use it.
- **Not saved layouts**, which `simple-mode-scope.md` proposed in November: a second stored layout would drift
  from the first, and switching back would lose what was moved in between.
