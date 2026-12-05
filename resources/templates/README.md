# Built-in scene templates

Built-in templates go here. Each one is a `.jhv` session file whose state carries a `template`
object (the format is in `docs/templates.md`), with its thumbnail PNG beside it under the file
name the object's `thumbnail` names.

To add one: put `<Name>.jhv` and `<Name>.png` in this folder and add a line `<Name>.jhv` to
`templates.txt`. The app lists built-ins from that file, because a folder inside the jar cannot
be listed. Built-ins are read-only in the app and listed before the user's own templates; a user
template saved under the same name is listed in its place.

## sun-pizza-sdo

The newest two hours of SDO AIA 94, 131, 171, 193, 211, 304, 335, 1600, 1700 and HMI continuum
from the ROB Helioviewer server, cut into one wedge each (docs/pizza.md), labelled in angstrom.
The Helioviewer source ids (8 to 16 and 18) were written from memory of the Helioviewer catalog
and have not yet been checked against a live getDataSources listing; each layer's name says
which channel it should be, so a wrong id shows on open. The thumbnail is a schematic of the
wedges in approximate channel colours, not a rendering of data: replace it with a Save as
Template thumbnail from a real scene.

## coronagraph-ladder

PUNCH CAM (SDAC, level 3, newest version), LASCO C2 and C3 (NRL, lz) and AIA 171 (ROB
Helioviewer, source 10), hourly, in Helioradial at lambda 0. Its time rule is `ask`: New from
Template asks for a start and end time first (one day ending now to begin with), so nothing
downloads until the dates are chosen; then every layer requests that range. Built from one of Gilly's sessions (layer settings and filters as he had them),
with the PUNCH file list replaced by a query. The thumbnail is a frame of Gilly's ReversingComet movie
(2026-04-03T12:28 UTC), this scene's layers, cropped to the disk and scaled to 512 pixels.

## radial-warp

AIA 193 with LASCO C2 and C3 (Helioviewer source ids 11, 4 and 5) in the Helioradial projection at
warp lambda -0.5, newest two hours. The thumbnail is a schematic, not a rendering of data: replace
it with a Save as Template thumbnail from a real scene.

## cme-warp-tracker

One CME followed outward with warp tracking: PUNCH PTM (SDAC, level 3, newest version, 8 min),
LASCO C2 and C3 (NRL, lz, 12 min, RHEF in the PUNCH colour table, C3 cut at 24 solar radii) and
AIA 304 (ROB Helioviewer, source 13, 5 min) in Helioradial. Its time rule is `ask`, two days to
begin with. Tracking is not part of a session, so the description tells the user to Track CME
and choose Warp; playback is Swing and Record is one loop at 16:9, so the export is one
forward-and-back pass. Built from coronagraph-ladder with the settings of Gilly's Curly movie for
Sarah Gibson's AGU talk (2025-09-21 CME), minus its half-disk wedge, which was aimed at that one
event. The archive PTM is not the f-corona-subtracted product that movie used. The thumbnail is
a frame of that movie's warp version.
