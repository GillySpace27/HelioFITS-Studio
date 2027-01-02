# Settings and keybindings

## How much of the interface shows

The footer says which interface you have: **Simplified**, or **Advanced** with every control on screen. Click it
to change, or use {menuselection}`View --> Simplified Interface`. A new installation starts Simplified; one that
was there before this switch stays Advanced.

Simplified tucks the least-used controls away and removes none. Look one step further along the same path:

- a menu item: in **Advanced**, at the foot of the same menu;
- a toolbar button: in **More**;
- a panel: in the **+ more panels** row at the foot of its sidebar (tick one to keep it there);
- a setting in a panel: behind its **+ more settings** row.

Where this manual names a menu item or a panel that you do not see, it is in one of those places.
{menuselection}`Help --> Search Controls...` finds every control in either interface and brings it out. A control
that is not at its usual setting stays on screen, whether you, a session or a script changed it, so nothing hidden
is changing your picture. Sessions, exports and scripts work the same in both.

You decide what Simplified hides. **Settings > Keybindings** has a **Hide in Simplified** column: tick what you
never use, untick what you want back. A command's menu item, toolbar button, panel and setting go together, and its shortcut keeps working. **Reset** puts
one back as the program came, and **Reset All...** asks whether to do that for the keybindings, for what is hidden, or both.

To leave even the ways to them out of sight, click the footer and tick **Quiet** (also in **Settings > Keybindings**). The **+ more** rows,
the **Advanced** menus and the hidden buttons in **More** go as well, and a menu with nothing left in it goes too. Three things
still reach everything: **Hidden controls...** in the same footer list, which shows only what is hidden,
{menuselection}`Help --> Search Controls...`, and switching to Advanced.

{menuselection}`Help --> Show Beta Features` shows features that are not finished yet. Each is marked **(beta)**
where it stands, and a **Beta** menu before Help lists them and takes you there.

## Memory and speed

Under **Settings > Network**:

- **Memory** sets how much of the computer's memory the image stream data and the decoded frames may
  use together (50% by default). When the budget is full, the frames farthest from the one on screen
  are dropped and read back from the disk cache when needed.
- **Decoding** sets how many threads decode images, shared by all layers (automatic by default).
- **Long requests** chooses when the next piece of a request over the server's 1000-frame limit is
  asked for.

## Keybindings

**Settings > Keybindings** lists every command with its keybinding. Search by name, change a
keybinding, remove it, or put it back to the default, one command or all at once. A keybinding must
carry Cmd or Ctrl, or Alt, or be a function key, so it cannot shadow the keys the canvas and time
slider use (J, K, L, I, O and the arrows), and one that clashes with another command, the system or
text editing is refused with the reason. Changes apply at once, in the menus too. Every command and
its id is listed in {doc}`generated/commands`. The bare keys the picture answers to (W A S D Q E, F, V, G, I, O, Home, End, R,
and Cmd with Left and Right) are not commands; **Canvas keys...** on the same tab changes them (see {doc}`views`).

Settings are commands too. A key on a switch turns it over, a key on a short list takes its next choice, and a key on a panel opens it.
For a slider or a long list, press **Set a Value...**: choose the setting, the value and then the key, such as **Set Blend to 50%**. A
setting can have as many as you like, and **Remove** takes one out. The picture says what each press did. Three controls say **N/A**
in place of a key; hold the pointer there to read why. They can still be hidden.

## Moving your configuration to another computer

{menuselection}`File --> Save Global Preferences...` (also **Settings > General > Global preferences**) writes one
readable JSON file with your settings: keybindings and Canvas keys, what Simplified hides, interface and text scale, the toolbar,
sidebar and palette layout, Identify, the load guard limits, and the other options in the Settings dialog.
It never holds a password, a proxy login, the install id, the local API key (`api.json`) or window
positions. Folder paths (download, session and export folders, recent sessions) are left out unless you
tick **Include folder paths**, because a folder on this computer is rarely one on the next.

{menuselection}`File --> Load Global Preferences...` reads such a file and shows what would change, setting by
setting, before it does anything; you confirm or cancel. A file saved by a newer Studio than this one is
refused, keys this version does not know are ignored, and a value that fails its check (a switch that is
not true or false, a scale out of range, a keybinding that is not a keystroke) is refused and listed.
Nothing is deleted: a setting the file does not mention stays as it is. Restart Studio afterwards so every
panel reads the new values.

Studio also keeps a dated copy of these preferences, folder paths included, in `Backups/` of its data
folder each time it quits (one file a day, none removed). Turn that off with the checkbox beside the
Save and Load buttons.

## Settings kept in a file

Settings are kept in `~/HFStudio/Settings/user.properties`. A few have no control in the app:

| Setting | Effect |
|---|---|
| `display.deepColorCanvas=false` | Use the old 8-bit canvas on macOS instead of the 10-bit one. |
| `display.lascoBackground=false` | Turn off the monthly background subtraction for LASCO layers. |

Quit HelioFITS Studio before editing the file, and relaunch afterwards.
