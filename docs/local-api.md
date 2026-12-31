# The local API

How a script, the `pyheliofits` Python package or the `heliofits-mcp` server reaches a running
HelioFITS Studio. The verbs are the command registry's (`docs/commands.md`, `docs/commands.json`);
this page is the transport. Code: `io/api/LocalApi.java`; check: `LocalApiCheck`.

## Switching it on

Settings > General > Local API. Off by default: nothing listens until the person says so. The
setting is `api.enabled`. `api.permission` says what is put to the person in a dialog before it runs:
`ALL` (nothing), `REMOVALS` (the default: every `destructive` command, and the ones that write files:
exportStill, exportMovie, saveSession, saveSessionAs, exportSessionWithData) or `EVERYTHING` (also every
`write` command; reads and UI commands never ask). A setting from before the levels, `api.confirmDestructive=false`,
reads as `ALL`. Both apply at once, no restart.

**Writes outside Exports.** exportStill, exportMovie, timeHeightMap and regionStats write wherever their
`path` says. When that is outside the Exports folder (`~/HFStudio/Exports`, or the one set in Settings > Storage),
Studio asks first at every level, `ALL` included, and a timed approval does not cover it. Symlinks and `..` are
resolved before the comparison. A path inside Exports is asked only when the level asks anyway.

**Timed approval.** When the question has come up three times within two minutes, its dialog gets
"Approve all commands for the next N minutes" (N from 1 to 240, remembered as `api.approveMinutes`, 10 at first).
Ticked, the same caller (by its client name) is not asked again for N minutes, except for the commands that discard
the whole scene or the program: quit, closeWindow, newSession, openSession, sessionLoad, revertToSaved, openDemo.
It is kept in memory only, so quitting ends it, as does changing the level. Each command it lets through
is written to the activity record and the log as "auto-approved (timed, N min left)".

## Finding Studio

When on, Studio listens on 127.0.0.1 at a port the system picks and writes `~/HFStudio/api.json`:

```json
{"port": 41983, "token": "<64 hex characters>", "pid": 12345, "protocol": "hfstudio-api/1"}
```

The file is readable by this user only where the file system can say so (POSIX mode 600); on
Windows the home folder's own permissions apply. The token is new each run and the file is removed
when the API is switched off or Studio quits, so a client reads the file each time it is refused.
The `pyheliofits` package also honours `HFSTUDIO_API=<path>` for a file elsewhere.

## Who is calling, and what Studio shows

A client may name itself in an optional `X-HFS-Client` header: `pyheliofits/<version>` from the
Python package, `heliofits-mcp/<version>; <MCP client name>` from the MCP server (for example
`heliofits-mcp/1.0; Claude Desktop`). Anything else, a missing header and SAMP are "another program".
The name picks the glow and chip colour while the call runs and for `api.glowLingerSeconds` (5)
after: `DriverMcp`, `DriverPython` and `DriverOther` tokens in the Theme Manager. `api.glow=false`
turns the window glow off. The header is the caller's own words and decides nothing but colour and
text; it is never a credential.

Studio also finds the process at the other end of each connection, once per connection and off the
event thread: `netstat -anv` (macOS, about 15 ms, before the first answer on that connection) or
`lsof` (Linux) gives its pid; then, in the background and once per process, one `ps` gives the
process table and the walk up its parents stops at the first app that shows in the Dock (macOS; on
Linux the process alone; on Windows nothing is looked up). The
footer then reads `Driven by python3 (Claude, pid 4123)`, or `pyheliofits (python3, Terminal, pid
77)` when a header named the caller, and on macOS a `Show Claude` link beside it brings that app to
the front with `open -a`. Its tooltip holds the full command line and pid. `activityLog`'s
`driving` carries the same as `label`, `pid` and `app`. A caller with no header, no process found
and no app reads "a script"; its glow is blue (`DriverOther`), deeper on a light theme.

Everything is also written to the activity record that the footer lights and the Activity window
read: each `commands.invoke` as a `> command {args}` line and a `< command ok in 1.2 s` line, plus
downloads, file reads and exports, Core's output and memory changes. `activityLog` reads it back
over the API (`since_seq`, `kinds`, `limit`; answers `events`, `next_seq`, `driving`, `memory`), so
a script can see what Studio did, and `activityShow` opens the window. The record lives in memory
(the last 5000 events); the log file gets one line per command. `commands.list` blinks the CMD
light but does not start the glow. Code: `activity/`; check: `ActivityCheck`.

`healthRead` answers how Studio and the computer are doing: what is slowing Studio, in words, and up to
five minutes of readings, one a second ([health-timelines.md](health-timelines.md)). A script that
waits on a movie can tell a slow server from one that has stopped answering.

## Calling

POST a JSON-RPC 2.0 request to `http://127.0.0.1:<port>/rpc` with `Authorization: Bearer <token>`.
The `Host` header must be `127.0.0.1`, `localhost` or `[::1]` (with or without the port), so a web
page cannot reach the port through a DNS name it controls. Without the token: 401; from another
host name: 403; a body over 1 MB: 413.

| Method | Params | Result |
|---|---|---|
| `commands.list` | none | `{"tools": [...]}`: the registry as an MCP tools list, as `docs/commands.json` |
| `commands.invoke` | `{"id": "<command>", "args": {...}}` | the command's result object |

An error reply carries `error.code`, `error.message` and `error.data.kind`:

| kind | code | when |
|---|---|---|
| `unknown-method` | -32601 | a JSON-RPC method other than the two |
| `unknown-command` | -32601 | no command with that id |
| `invalid-arguments` | -32602 | the schema refused the arguments, or the handler refused a value in words |
| `disabled` | -32001 | the command is not available now (its menu item would be grey) |
| `declined` | -32002 | a destructive command the person refused in the dialog |
| `failed` | -32000 | the handler failed; the message says what |

A command that loads or exports answers when it is done, so a call can take minutes; a client sets
its timeout accordingly (the Python client's default is ten minutes). Calls run one at a time on the
event thread while they need it; the wait for a load or an export does not hold it.

## What is not here

No SAMP (the Core and the Swift app still use it), no TLS (loopback only), no remote access, no
MCP server inside Studio (the `heliofits-mcp` process is that, and talks to this API).
