# Health timelines

The footer shows how Studio and the computer are doing, and a click on it (or Managers > Health...,
or the `healthPanel` command) opens the last five minutes on one time axis. The idea and the shape
come from the system panel of fluxpype's Plumber: separate lights each say that something happens,
but the cause of a slow movie shows only when the lines stand under each other.

## In the footer

| Interface | What is there |
|---|---|
| Advanced | five small graphs, C M G N D (processors, Java memory, graphics, network, disk), and a few words when something needs you |
| Simplified | the five letters alone, coloured |

The letters: grey is idle, teal to mint is how hard it works, blue is loading. A letter that is filled
in needs a look (amber) or needs something done now (red); an outlined one had that trouble in the
last minute. Pointing at the footer gives the sentence and the number. When the window is too narrow
for the graphs (under 1400 px), Advanced shows the letters as well.

Settings > General chooses: the graphs, the letters in both interfaces, the blinking lights of
earlier versions, or nothing (`activity.footer`; an installation that had the lights switched off
still shows nothing).

## In the panel

The top line says what is wrong in a sentence, with a button that does something about it. Below it,
from what you see down to the machine: Studio did, Window, Movie, CPU, Memory, Graphics, Network,
Disk, Free space. Coloured is Studio; grey behind it is the whole computer. Pointing at a moment
reads every row there, and a click on a row opens where that kind of work is managed. Marks under the
first row are warnings, failed downloads and commands from scripts. Hatched means that something was
asked for and nothing comes. A gap means that there was no reading, for example because the computer
slept.

## What it says, and when

The rules are in `activity/HealthRules.java` and read only the numbers that the panel draws. The
limits are judgement, not measurement, except where noted.

| It says | When |
|---|---|
| Only 3.1 GB is free on a disk Studio writes to | under 5 GB; act now under 2.15 GB, where Studio stops keeping Helioviewer frames |
| Studio's Java memory is 94% full | after a collection 80% (look) or 92% (act), or 10% and 25% of the time spent collecting: the limits of `MemoryHealth` |
| The export has not moved for 1 min 10 s | the same frame count for 20 s, nothing written, under 5% of the processors |
| The server has sent nothing for 1 min | a request open and not a byte for 15 s |
| Studio's window froze for 14 s, 42 s ago | an answer that took 5 s or more, in the five minutes held |
| Movie at 8 of 20 frames a second: ... | under 80% of the Play rate for 10 s, and then the first that fits: another program is busy (others use over 40% and the whole is over 80%), frames are still arriving, decoding can't keep up, too little graphics memory (over 100 MB/s sent again), or that nothing measured explains it |

## Where the numbers come from

One reading a second (`activity/HealthRecorder.java`), on a thread of its own so that a frozen window
is recorded and not skipped; 300 are kept, in memory only.

- **Window**: how long a task posted to the event thread waited. While it waits, the reading is how
  long it has waited so far.
- **Network**: bytes as they arrive, counted in the stream. Until now a download was counted when it
  finished, so a slow one and a dead one looked the same. Bytes are counted as sent, before unpacking.
- **Memory**: Java's heap after its last collection, and in grey the computer's memory in use. Java's
  own figure for free memory counts only pages that nothing uses at all, and a healthy macOS or Linux
  keeps few of those. So Studio asks the system what is available: `kern.memorystatus_level` on macOS,
  `MemAvailable` on Linux.
- **Graphics**: image data sent to the card, and how much of it replaced a texture that had been
  dropped. The card's own load comes from `ioreg` (macOS) or `nvidia-smi` (Linux, Windows), which run
  only while the panel is open; where neither answers, there is no grey.
- **Free space**: the fullest of the disks that hold exports, downloads and Helioviewer frames, every
  30 s. The bar runs from 1 GB to 1000 GB, ten times more at each third.

The macOS readings were written from Apple's documented names and have not been tried on a Mac yet
(2026-12-31).

## For scripts, and in feedback

`healthRead` answers the findings and up to 300 readings; `healthFix` does what the panel's button
does (`stopDownloads`, `freeMemory`).

Help > Send Feedback has a box for the last five minutes of numbers. It starts unticked. The table
goes at the end of the log text, one line for every five seconds, and gives the kind of work (Loading,
Export) without the layer's name, which can be a file's name.

Checks: `HealthCheck` (each fault fed to the rules, and a slow local server for the byte count) and
`HealthViewCheck` (what is drawn; give it a folder and it writes every fault there as a picture).
