# History for CoastPlay and CoastPilot (`icc/HistoryProvider.kt`)

`content://org.oceanlive.nova.history`, read-only: the finished trips with their routes, charging sessions and 12 V
readings. CoastPlay reads them in the car; its phone app CoastPilot shows them on phones allowed there. Only the routes
are recorded for this, and only while the owner shares them (below).

**Who may read.** Only CoastPlay signed with its maintainer's certificate (`CarDataProvider`'s check); anything else gets
a SecurityException. All of it also needs the owner's switch: Settings, Trips, "Share trips, routes, charges and 12V
history with CoastPlay/CoastPilot". It is on when that CoastPlay is installed and the owner hasn't chosen otherwise
(`HistoryProvider.SHARE_BY_DEFAULT`); a small card on Driftwood's own screen says so once. While it is off,
`history_shared` is `false`, every table is empty (no error) and no change is notified. Without that CoastPlay it is off
too, and the routes are deleted (looked at when Driftwood starts and when an app is installed or removed; another app under
CoastPlay's name but with another signature isn't CoastPlay). The owner's own choice is kept: an "off" stays off when
CoastPlay is installed again.

| URI | Rows |
|---|---|
| `/info` | `key`, `value` (text): `schema` = `1` (raised when a column or value changes meaning), `history_shared` = `true` / `false` |
| `/trips` | finished drives, up to 500 kept |
| `/route?trip=<id>` | the route of one finished trip, at most 1501 points; empty when it has none |
| `/charges` | finished charging sessions, up to 200 kept |
| `/v12` | 12 V readings, about one per wake, up to 300 and 60 days kept |

**Range** (not for `/route`). `?since=<ms>&until=<ms>&limit=<n>`, each optional: records with since < time <= until, oldest first, at most
`limit` (1 to 500, default 500). The time is `end` for trips and sessions, `time` for 12 V. As many rows as `limit`: ask
again with the last row's time as `since`. A value that isn't a number: IllegalArgumentException. Projection, selection
and sort order are ignored.

**Times** are UTC milliseconds from the head unit's clock, which can be wrong for a moment after it starts. `id` is the
record's start (`time` for 12 V): it never changes and is unique within its table.

| `/trips` | Type | |
|---|---|---|
| `id`, `start`, `end` | integer | `end` is when the car was parked |
| `distance_km` | real | |
| `soc_start`, `soc_end` | real, null | battery %; null when it wasn't read |
| `used_kwh`, `regen_kwh` | real, null | out of the battery, and back into it; both null without power readings |
| `start_lat`, `start_lon` | real, null | degrees; null without a route, or when it starts more than 2 min after the trip did |
| `end_lat`, `end_lon` | real, null | degrees; null without a route, or when it stops more than 5 min before the trip did |
| `has_route` | integer | 1: `/route` has points for this trip |

| `/route` | Type | |
|---|---|---|
| `time` | integer | never runs back; oldest first |
| `lat`, `lon` | real | degrees, 5 decimals (about 1 m) |

A missing `trip`, or one that isn't a number: IllegalArgumentException. A trip is listed once its route is finished.

| `/charges` | Type | |
|---|---|---|
| `id`, `start`, `end` | integer | |
| `soc_start`, `soc_end` | real, null | battery %; null when it wasn't read |
| `energy_kwh` | real | into the battery |
| `energy_estimated` | integer | 1: worked out from the battery %, only roughly right |
| `peak_kw` | real, null | null without power readings |
| `curve_kw` | text, null | up to 120 powers in kW, comma-separated, evenly spaced from `start` to `end` (roughly: gaps aren't marked) |

| `/v12` | Type | |
|---|---|---|
| `id`, `time` | integer | whole seconds |
| `rest_v` | real, null | resting volts; null when it couldn't be trusted (soon after driving or charging) |
| `dip_v` | real, null | the lowest volts of the wake, only when they clearly dropped |
| `loaded` | integer | 1: `rest_v` was read with the car already drawing current, so it reads lower |

A trip or session under way isn't listed until it is finished. A missing or damaged history file reads as empty (a
damaged record is left out).

## Routes (`car/TripRoutes.kt`)

- **When.** Only while the switch is on, only during a trip Driftwood records, from the moment the switch is on. Earlier
  trips have none. Off: no position is read or stored for this.
- **From what.** The GPS positions the live map already gets (`nav/LiveMap.kt`). When the live map isn't on, updates are
  asked for during the trip only. No permission is asked for and location is never switched on for it.
- **What.** Time and position, thinned while driving: a point at a turn, after 200 m, or after 60 s on the move; none
  while standing. Positions worse than 50 m, older than 10 s or impossibly far away are left out, so a tunnel is a gap.
  At 1500 points every other one goes and the steps double.
- **Where.** One file per trip in `noBackupFilesDir`, written once a minute and at the end; 12 bytes a point, at most 18 KB a
  trip and 6 MB in all (then the oldest go). Never in a backup, a report, an upload, the hand-over or a log line.
- **How long.** As long as its trip is in the history (the last 500). "Clear history" deletes them. Switching off deletes
  all of them at once, also the one being recorded.
- A restart in mid-trip carries on with what was saved. With under 50 MB free, no route is written. The trip history never
  waits for any of this.

**Changes.** Each table's URI is notified when it changes (`/trips` for its routes too), and all of them and `/info` when the switch does. "Clear history" empties
`/trips` and `/charges`; a reader with its own copy can't tell a cleared record from one that aged out.
