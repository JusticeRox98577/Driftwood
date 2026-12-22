# Turn-by-turn on the ICC driver display (clusterproxyservice)

Status: built, needs car test. Code: `nav/guide/ClusterTurnMap.kt` (mapping, all car-test switches in one place), `icc/ClusterEvent.kt` (keys and types), `icc/ClusterNavEngine.kt` (send/update/clear rules, rate limit, yield, backoff; pure, JVM-tested), `icc/IccClusterNav.kt` (thread, Binder transport, other-source detection; ICC only), hooks in `nav/NavSession.kt`, switch and status in Settings, Driver display. The open questions in §10 still stand.

This document describes Driftwood's own design: what it sends, when, and how it shares the driver display with other apps. The interface constants Driftwood needs to interoperate with the head unit (service name, event type, Bundle keys and value codes) are in `icc/ClusterEvent.kt` and `nav/guide/ClusterTurnMap.kt`; they are not repeated here. The owner has seen CarPlay (CoastPlay) directions on the car's driver display, so the transport is known to work on a real cluster. No CoastPlay source text is copied into Driftwood: CoastPlay is GPL, Driftwood is MIT-licensed, and Driftwood's implementation was written independently from the protocol description.

Labels used below:
- **INFERRED:** reasoned out but not tested.
- **DECISION:** Driftwood's own choice.

---

## 1. Interface summary

- The head unit has a system Binder service, `clusterproxyservice`, that forwards navigation events to the instrument cluster. Driftwood looks it up by name with `ServiceManager.checkService` (via reflection) and makes one kind of call: "send a navigation event" with a Bundle. Last writer wins.
- The service can be missing early in boot; Driftwood looks it up again later (§8).
- Driftwood never makes any other call on the service (in particular nothing that registers listeners, which could break the cluster for everyone) and never sends any other event type.
- The Bundle holds a route state (active or not), a maneuver code, the distance to the next maneuver as display text plus a unit code, the next road name, and an exit number when there is one. Each key is read with a typed getter, and a missing key or one with the wrong type reads as its default, so Driftwood always sends a full snapshot with exactly the expected types.
- Driftwood puts only byte, String and boolean values in the Bundle. On Android 8.1 a Bundle unparcels all its values at once, so a custom Parcelable the receiver cannot resolve could make the whole Bundle unreadable. Road shield images are therefore never sent. (INFERRED risk, DECISION to avoid it.)
- The event carries no ETA, no remaining distance or time, no lane guidance and no speed limit.
- To clear, Driftwood sends a Bundle that holds only "route state = not active".

---

## 2. Interpretation choices

A few codes are ambiguous. Driftwood makes these choices, all switchable in one place (`ClusterTurnMap`) for the car test (§10):

| Topic | Driftwood's choice |
|---|---|
| **U-turn** | Driftwood's route says which way the U-turn goes (`uturn_left` / `uturn_right`), so Driftwood maps by direction, not by traffic side. Which code means which direction is a car-test item. |
| **Motorway exit** | By default a bear-right / bear-left maneuver plus the exit number. A debug option switches to the dedicated motorway-exit codes for the car test. |
| **Unhandled maneuver** | Send "straight on". A missing maneuver key's rendering is unknown; a straight arrow is a safe fallback. |
| **Keys per update** | The core keys, plus the exit number when known. No shields. |
| **Distance text** | Driftwood's own `NavFormat` rounding (§4.4), so the cluster shows the same number as Driftwood's screen. |
| **Send rate** | At most 1 per second, on change, plus a slow refresh (§6). |
| **Gate** | No CarAppFocus request (§7). |

---

## 3. Nova's navigation model (what we map from)

All files are under `android/app/src/main/java/org/oceanlive/nova/`.

- `nav/guide/NavRoute.kt`
  - `NavStep.type` is Valhalla's maneuver word from the gateway, for example `right`, `slight_left`, `stay_right`, `uturn_left`, `exit_right`, `ramp_left`, `merge`, `roundabout_enter`, `roundabout_exit`, `destination_right`, `waypoint_left`, `ferry`, `continue`.
  - Other `NavStep` fields: `street`, `exitNumber`, `exitToward`, `roundaboutExit` (exit count), `shapeIndex`.
  - The route also has the shape (`lat`/`lon`/`cumM`) and `stepM` (metre mark of each maneuver).
- `nav/guide/Guidance.kt`
  - `GuidanceState` is produced once per GPS fix on NavSession's single engine thread.
  - Fields used: `nextIdx` (next maneuver, -1 after the last), `distToNextM`, `offRoute`, `arrived`, `matched`.
- `nav/guide/ManeuverMap.kt`: maps `type` to the coarse `Turn` enum (`nav/NavGuidance.kt`). `Turn` loses the U-turn side, keep-versus-slight and the roundabout exit, so the cluster mapper reads `NavStep.type` directly, not `Turn`.
- `nav/guide/NavFormat.kt`: `distance(m, imperial)` gives `"350 ft"`, `"0.3 mi"`, `"200 m"` and `"1.2 km"`, in coarse steps.
- `nav/NavSession.kt`
  - `step()` runs once per fix on the engine thread. It already calls `NavNotifications.setNova(clusterManeuver(...))` for Nova's own driver-display panel.
  - `end()` ends the trip.
  - `NavUi.phase` is one of IDLE, PLANNING, PREVIEW, GUIDING, ARRIVED.
  - `rerouting` is set while a reroute is in flight.
  - `imperial()` = `ClusterConfig.settings.value.units == Units.MI` (the owner's Units choice in Settings, Driver display, default MI).
- `nav/NavGuidance.kt`: `NavNotifications.externalActive` is true while Google Maps or Waze guides. Nova's voice already yields then.
- `icc/DriveSide.kt`: `rhd` (right-hand-drive car).
- `icc/CoastPlaySwap.kt`: CoastPlay package detection and the front-app state.
- `ui/AdbScreen.kt` already lists `dumpsys clusterproxyservice` as a diagnostic.

---

## 4. Data mapping (Nova route → Bundle)

### 4.1 Which step
- Next step: `step = route.steps[state.nextIdx]` when `nextIdx >= 0`.
- If `nextIdx < 0` and the trip has not arrived, the remaining step is the final destination. Use the last step (a `destination*` type).
- When `state.arrived` becomes true, clear (§6.3). The 90-second "You have arrived" screen exists only on the head unit.

### 4.2 Maneuver from `NavStep.type` (DECISION; the numeric codes are in `ClusterTurnMap`)
| Nova type word(s) | Cluster maneuver |
|---|---|
| `continue`, `becomes`, `stay_straight`, `ramp_straight`, `start*`, `merge`, `merge_left`, `merge_right`, anything unknown | straight on |
| `stay_right` / `stay_left` | keep right / keep left |
| `slight_right` / `slight_left` | bear right / bear left |
| `right` / `left` | turn right / turn left |
| `sharp_right` / `sharp_left` | sharp right / sharp left |
| `exit_right`, `ramp_right` / `exit_left`, `ramp_left` | bear right / bear left, plus the exit number (debug option: motorway exit codes) |
| `uturn_left` / `uturn_right` | U-turn left / right (car test) |
| `roundabout_enter`, `roundabout_exit` | roundabout code, §4.3 |
| `destination` / `destination_left` / `destination_right` | destination ahead / on the left / on the right |
| `waypoint` / `waypoint_left` / `waypoint_right` (charging stops) | waypoint ahead / on the left / on the right |
| `ferry*` (entering a ferry) | ferry |

### 4.3 Roundabout code (Nova's own method)
1. **Exit angle from Nova's own geometry.**
   - Entry bearing: the bearing of the shape segment just before the `roundabout_enter` step's `shapeIndex`.
   - Exit bearing: the bearing of the segment just after the matching `roundabout_exit` step's `shapeIndex`.
   - `a` = (exit − entry), normalised to −180..180. Positive means the exit is to the right.
2. **Bucket by |a|** (our own thresholds):
   - < 25°: straight across
   - 25–65°: bear
   - 65–120°: normal
   - 120–165°: sharp
   - ≥ 165°: back (full circle)
   - The side comes from the sign of `a`.
3. **Pick the code.** The cluster has one roundabout code per exit kind (sharp right, right, bear right, straight, bear left, left, sharp left, back) for each direction of travel (counter-clockwise for right-hand traffic, clockwise for left-hand traffic); `ClusterTurnMap` holds the table.
4. **Fallback** when the geometry is unusable (segments shorter than 3 m, missing exit step): use the exit count `roundaboutExit` in right-hand traffic: 1 → right, 2 → straight, 3 → left, 4 or more → sharp left. Mirror it for left-hand traffic. With no count at all, use straight across.
5. **Inside the roundabout** (next step is `roundabout_exit`): keep showing the code computed for its `roundabout_enter`.

**Traffic side.**
- Nova's route does not carry the traffic side today.
- **Preferred:** the gateway adds a `drive_on_right` boolean per maneuver or per route. Valhalla knows it per edge. This changes `maps.ts`, which is outside this repo.
- **Until then:** infer it from `DriveSide.rhd`. A right-hand-drive car is taken to mean left-hand traffic. That holds for Fisker's markets (US/EU left-hand drive in right-hand traffic, UK right-hand drive in left-hand traffic), but not for an imported car driven abroad.

### 4.4 Distance and unit
A new pure helper, `NavFormat.distanceParts(m, imperial) → (number: String, unit: Byte)`, uses the **same rounding** as `NavFormat.distance()`, so the cluster and Nova's screen always agree. Refactor `distance()` to build its text from `distanceParts`.

| Setting | Range | Format | Unit |
|---|---|---|---|
| Imperial (`Units.MI`) | < 0.1 mi | feet, in 10 ft steps (50 ft from 300 ft) | ft |
| Imperial | 0.1 to < 10 mi | one decimal | mi |
| Imperial | ≥ 10 mi | whole miles | mi |
| Metric | < 1 km | metres, in 10 m steps (50 m from 300 m) | m |
| Metric | 950 m and up, when rounding reaches 1000 | "1.0" | km |
| Metric | 1 to < 10 km | one decimal | km |
| Metric | ≥ 10 km | whole km | km |

- The number uses `Locale.US`, so the decimal point is always ".".
- Never yards or "no unit".

**Which unit.**
- Nova follows its own Units setting (Settings, Driver display), the same one its screen and voice use.
- The car's own unit setting is not readable from Nova today. Finding a readable source is an open question (§10). If one is found later, it should only fill Nova's default, never override the owner's explicit choice.

### 4.5 Road name and exit
- Road name:
  - `step.street`, trimmed.
  - If that is blank, `exitToward` (the sign text).
  - Otherwise "".
  - Never the full instruction sentence.
  - Cap at 48 characters (DECISION; the cluster's field width is unknown).
- Exit number: `step.exitNumber` trimmed, only for exit, ramp and roundabout steps that have one, capped at 8 characters.

### 4.6 Snapshot type (pure, unit-testable)
`ClusterTurn(code: Byte, distance: String, unit: Byte, road: String, exit: String?)`. A pure function `ClusterTurnMap.of(route, state, imperial, rightHandTraffic): ClusterTurn?` lives in `nav/guide/ClusterTurnMap.kt`. It returns null when nothing should be shown. Its tests sit beside `NavGuideTest`: every type word, the roundabout angles in both traffic sides, the unit boundaries (99/100 ft, 0.1 mi, 999/1000 m, 10 km), and string caps.

---

## 5. Components

1. **`nav/guide/ClusterTurnMap.kt`** (pure): the mapping in §4.
2. **`icc/IccClusterNav.kt`**: one object that owns the transport and the policy.
   - Its own `HandlerThread` (`"IccClusterNav"`). The binder call is two-way and could block, so it must never run on the guidance engine thread or the UI thread.
   - It holds the latest wanted snapshot, a conflated "latest wins" value. It does not keep a queue.
   - Binder handling:
     - It caches the `IBinder` from `ServiceManager.checkService("clusterproxyservice")`.
     - It calls `linkToDeath` on it, so it drops the cached binder when the cluster renderer restarts.
     - It looks the service up again only when needed (§8).
   - It builds the Parcel itself (the constants in `ClusterEvent`), makes the one send call, then `reply.readException()`. Both Parcels are recycled in `finally`.
   - On 8.1 (API 27) there are no hidden-API restrictions, so the reflection on `ServiceManager` works whatever Nova's targetSdk is.
3. **Hooks in `nav/NavSession.kt`** (small and non-blocking):
   - In `step()`, next to `NavNotifications.setNova(...)`: `IccClusterNav.offer(ClusterTurnMap.of(...))` while GUIDING. When the guidance state is arrived, call `IccClusterNav.offer(null)` instead.
   - In `end()`: `IccClusterNav.tripEnded()`.
   - While `rerouting`, or off the route with the next reroute a while away: `IccClusterNav.holdForReroute()` (§6.4).
4. **Preference** in `Prefs` (`Hub.kt`): `iccClusterNav: Boolean`, **default true**.
   - Persisted state flag `iccClusterNavUp` (Nova believes its turn is on the cluster).
   - Last-failure timestamp for the status line.
5. **Settings row** in `ui/ClusterSettings.kt` (Driver display):
   - Switch: "Directions on the car's driver display", default on.
   - One-line status: "Showing Nova's directions", "Waiting: another app is guiding", "Not available on this car (no cluster service)", "The driver display did not take the last update", and "Looking for the driver display" while a trip guides and the service has not been found yet.
   - Help text: Nova shows directions on the driver display only while a Nova trip is running. CarPlay (CoastPlay) and the car's own navigation take priority.

---

## 6. Send, update and clear rules

### 6.1 When Nova may send at all
Nova may send only when **all** of these hold:
1. The setting is on.
2. The service exists (§8).
3. NavSession phase is GUIDING, Nova's own trip, with a non-null `ClusterTurn`.
4. **No other guidance owns the cluster** (§7).

### 6.2 Updates
- Every update is a **full snapshot**: route state active, maneuver, distance, unit, road name, and the exit number when present. Missing keys revert to the receiver's defaults, so never send partial updates.
- **Change detection:** compare the new `ClusterTurn` with the last one that was *successfully* sent. Distances already move in coarse steps (10/50 m, 0.1 km/mi), so a change happens about once a second at speed and rarely in traffic.
- **Rate limit:** at least 1000 ms between any two transactions, measured with `SystemClock.elapsedRealtime()`. If a change arrives early, the worker re-posts itself for the remaining time and sends whatever snapshot is latest by then. A maneuver change is therefore at most 1 s late.
- **Refresh:** while guiding and owning the cluster, resend the unchanged snapshot every 10 s. The receiver keeps no state Nova can read, so this repairs the display after a cluster restart, or after another app's clear. It is also what brings Nova back after another source releases the cluster.

### 6.3 Clear
- Send the clear Bundle (route state not active, nothing else) when any of these happens:
  - the trip ends (`end()`, End button, "stop navigation", new trip replacing the old one only if the new one is not guiding)
  - arrival
  - the setting is switched off during a trip
  - Nova loses ownership to its own pause (§6.4 timeout)
- **Only clear if Nova believes it put something there** (`iccClusterNavUp == true`) **and no other source is guiding.** A clear while CoastPlay or the stock app is guiding would wipe their turn.
- After a successful clear, set `iccClusterNavUp = false` and forget the last snapshot.
- **Process restart:** `iccClusterNavUp` is persisted. At app start, if it is true and no Nova trip is running and no other source is guiding, send one clear. That removes a turn left behind by a Nova process that died mid-trip.

### 6.4 Rerouting, GPS loss
- **While rerouting:** do not send new snapshots. The old route's distance is wrong. If the reroute takes more than 15 s, clear. Resume with an immediate full snapshot when the new route is installed.
- **Off-route but not yet rerouting:** keep the last snapshot. The refresh timer keeps running. When reroutes have not helped (a road the map doesn't have) and the next one is 30 s or more away, treat it as rerouting: hold, then clear after 15 s.
- **No GPS fixes for 30 s:** stop refreshing, so the stale snapshot is not re-asserted. Do not clear; the next fix updates it.

---

## 7. Coexistence: one owner at a time

**Possible writers to the same cluster service (last writer wins):**
1. The car's own navigation app (while it holds CarAppFocus NAVIGATION).
2. CoastPlay (CarPlay guidance; its own setting is on by default).
3. Nova.

**Priority (DECISION):** CoastPlay/CarPlay first, then the car's own navigation, then Nova. Nova is the polite one: it only shows its own trip, and only when nobody else is guiding.

| Other source | How Nova detects it | Status |
|---|---|---|
| Car's own navigation | `CarAppFocusManager.getActiveAppTypes()` contains 1 (NAVIGATION) and Nova does not own it. Nova uses `android.car` already (`HeadUnit.available()`). Poll every 5 s while guiding, or use `addFocusListener(…, 1)`. **Nova never requests NAVIGATION focus**, because taking it could make the car's own app drop its guidance. | INFERRED; car test |
| CoastPlay / CarPlay | **Preferred:** CoastPlay's nova branch (task #40) sends a broadcast with its cluster state (`up` true/false) whenever it shows or clears the cluster, and Nova listens. Nova sends the mirror broadcast for its own state, so CoastPlay can also see Nova. This needs agreement with CoastPlay's maintainer; Nova implements only its side. **Until that exists:** Nova has no reliable signal, and the rules below keep the conflict small. | Needs CoastPlay change |
| Google Maps / Waze on the head unit | `NavNotifications.externalActive`. Nova's voice already yields then. The cluster yields too, but with a clear: Maps and Waze never write to the cluster, so Nova's last turn would otherwise stay there frozen. Nova does **not** forward their parsed notifications to the cluster in v1; the text-parsed maneuvers are too coarse. | FACT (Nova code) |

**Rules:**
- **When another source is detected:**
  - Nova stops sending immediately.
  - It does not clear, because the other app's turn is on screen now. (Exception: Google Maps / Waze, which never write to the cluster; for them Nova clears its own turn.)
  - It marks `iccClusterNavUp = false`.
  - The status line shows "Waiting: another app is guiding".
- **When the other source ends:** it clears the cluster itself. If Nova is still guiding, Nova sends a full snapshot at once, or at the next refresh within 10 s.
- **Starting a Nova trip while CarPlay guides:** the Nova trip runs on the head unit as usual, but the cluster stays with CarPlay. The Navigate screen can say so in its notice line.
- **Without a CoastPlay signal (interim):** if the driver runs CarPlay guidance and a Nova trip at the same time, both write and the cluster flips between them. Nova limits this to one write per second, and to one per 10 s when its turn is unchanged. The help text tells the owner to end one of them or turn this setting off. This is the main reason the CoastPlay broadcast is wanted.

**Must the stock maps app be stopped? No.**
- The stock app writes only while its own trip is running.
- An idle stock app sends nothing, so it does not compete.
- Nova must not force-stop, disable or kill it (or any system app). If the stock app *is* guiding, Nova yields (rule above).
- CoastPlay works the same way without stopping it, which matches the owner's use of CoastPlay's latest version.

---

## 8. Failure handling
| Situation | Behaviour |
|---|---|
| `checkService` returns null, or the reflection throws | Do nothing; no error to the driver. Check again at most every 30 s while a trip is guiding, and never when no trip is running. Log once per trip. Status line: "Not available on this car" after a full trip with no service. |
| `transact()` returns false, or DeadObjectException / RemoteException | Drop the cached binder. Back off 1 s, 2 s, 4 s … up to 60 s, then look the service up again. Reset to 0 after a success. |
| `readException()` throws (refused: SecurityException, IllegalArgument…) | Treat as refused. Use the same backoff. After 5 refusals in a row, stop for the rest of this trip, log once with the exception class, and show "The driver display did not take the last update". Try again on the next trip. |
| Binder death (`linkToDeath`) | Drop the binder. The next send looks it up again, so the 10 s refresh restores the display after the renderer restarts. |
| Any exception | Caught on the IccClusterNav thread. Guidance, voice and Nova's own screens are never affected. |
| Logging | Only state changes: owner changes, first failure, recovered, disabled for the trip. No per-update logs. |

---

## 9. Safety and scope
- **Display only.**
  - Driftwood sends its one navigation event type through the one send call and nothing else.
  - No listener registration, no other event types, no screen or video switching.
  - No CarPropertyManager or VHAL writes.
  - No ADAS, no vehicle control, nothing that changes how the car drives.
- **Bounded output.**
  - At most 1 transaction per second.
  - Only primitive and String values.
  - Capped string lengths.
  - No images.
- **No interference.**
  - Nova never takes CarAppFocus.
  - It never stops or disables the car's own apps.
  - It never clears a turn that another app owns.
- **Owner control.** A default-on switch in Settings, Driver display. Turning it off clears Nova's turn at once (if Nova owns the cluster).
- **Legal.**
  - Nova's implementation is written from this protocol description, with no CoastPlay code.
  - No firmware or APK sources of the car maker or its suppliers are in this repository.

---

## 10. Open questions / needs a car test
1. **U-turn direction:** which of the two U-turn codes shows a left U-turn and which a right one? Test both on a parked car. Fix the mapping in one place (`ClusterTurnMap`).
2. **Motorway exits:** how do the motorway-exit codes render compared with bear right/left plus the exit number? Where does the exit number appear on the cluster?
3. **Unknown codes:** how the cluster renders a missing maneuver, straight on, the roundabout bear codes, the clockwise roundabout codes, waypoints and the ferry code.
4. **Clear and state:** does the clear message restore the normal cluster layout every time? Does the cluster need a particular screen or layout mode to show directions? Does an active route state switch it?
5. **Limits:** the longest road name and exit text the cluster shows before cutting off, and whether a non-Latin road name renders.
6. **Rate:** whether 1 Hz is fine for the cluster link (CoastPlay uses 1 Hz). Whether repeated identical snapshots cause any flicker (this affects the 10 s refresh).
7. **Car navigation detection:** whether `CarAppFocusManager.getActiveAppTypes()` works for Driftwood without permissions on this firmware and reports the car's own trips.
8. **CoastPlay coordination:** agree a broadcast name and extras with CoastPlay's maintainer (task #40). Also check that CoastPlay's own startup clear of the cluster (it clears guidance left by a dead process) cannot wipe a running Nova trip. If it can, the 10 s refresh restores it within 10 s. Nova's side is built with provisional names until then: it listens for `com.coastplay.action.CLUSTER_NAV_STATE` and sends `org.oceanlive.nova.action.CLUSTER_NAV_STATE` to CoastPlay's packages, both with a boolean extra `up` (`icc/IccClusterNav.kt`). Nova believes an `up` for 10 minutes (Android 8 doesn't say who sent a broadcast), so CoastPlay repeats it at least every 5 minutes while its turn shows.
9. **Traffic side:** get `drive_on_right` from the gateway, or confirm that using `DriveSide.rhd` is acceptable.
10. **Car's unit setting:** whether a readable source exists (a VHAL distance-unit property on this 8.1 build, for example), to set Nova's default Units.
11. **Renderer startup:** how long after boot the service appears, and whether it survives the car's sleep/wake cycle. This decides whether the 30 s re-lookup is enough.
12. **SuperNova with its own driver-display video:** should the proxy path be skipped while Nova's own `ClusterActivity` covers the cluster? Decide once that hardware path exists on a car.

