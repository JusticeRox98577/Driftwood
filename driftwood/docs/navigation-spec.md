# Nova in-app navigation: spec (ICC, Fisker Ocean)

I edited nothing in the repo and left no scratch files. Two things I read in the repo shape this spec:
- `route/` already holds `EnergyModel.kt`, `ChargeCurve.kt` and `RoutePlannerApi.kt`. `RoutePlannerApi.plan(context, destination): RoutePlan` is a minimal contract for the copilot: distance, drive minutes, arrival %, and stops with arrive/depart %. It has no geometry and no maneuvers.
- `nav/NavGuidance.kt` defines `NavGuidanceSource { maneuver: StateFlow<Maneuver?>; access }`. The only implementation is `NavNotifications`.

Marks: **[J]** = my judgement. **[R]** = a figure from the earlier research reports, with the URLs given there. Anything else carries its own URL.

**How this serves the user's item 9 (speed).** Navigation must not slow Nova down. At cold start nothing in navigation loads: no GL library and no route code. Every native library loads lazily. There is only ever one map surface. The map runs at 30 fps or less, with the camera updated once per GPS fix. All parsing, matching and energy maths run off the main thread on primitive arrays. Section 11 sets hard budgets.

---

## 1. Decisions at a glance

| Area | Decision | Fallback |
|---|---|---|
| Map engine | **MapLibre Native Android `org.maplibre.gl:android-sdk-opengl` 13.8.x**: BSD-2, needs GLES 3.0, minSdk 23, hosted in `AndroidView { MapView }` | MapLibre 10.x (GLES 2.0) if the car reports ES 2.0. Mapsforge/VTM as a last resort |
| Tiles, development and MVP | **OpenFreeMap** vector tiles (OpenMapTiles schema), with our own trimmed dark and light styles | none |
| Tiles, production | **Self-hosted PMTiles on Cloudflare R2** behind the Protomaps PMTiles Worker on an Ocean Live domain. Owner approval needed (Q1) | OpenFreeMap as a live fallback URL |
| Routing | Valhalla, `costing:auto`, `format=osrm` plus banner, voice, lane and maxspeed extensions, called **only through one Ocean Live Worker URL** | Worker fails over: own Valhalla VPS → Stadia (paid key held only in the Worker) → FOSSGIS valhalla1 (development and emergency only, 1 request/s) |
| Guidance engine | **A small Kotlin engine in `nav/guide/`** (matcher, step tracker, prompt scheduler). No new native code | Ferrostar `core` 0.61 (4 MB AAR, 2.6 MB x86_64 .so, uses JNA, which Nova already ships for Vosk) if our engine proves weak on the trace suite |
| Energy | Reuse `route/EnergyModel.predict(segments, fit)` and `ChargeCurve`. Navigation only adds a live bias correction | none |
| osmdroid | Removed when MapLibre lands. It is archived (https://github.com/osmdroid/osmdroid) and its tiles come from tile.openstreetmap.org, which a commercial product should not use (https://operations.osmfoundation.org/policies/tiles/) | none |

**Why MapLibre over keeping osmdroid** [J]. The routing report suggested drawing an osmdroid polyline. That would be the cheapest step, but it keeps two blockers: the OSMF tile policy (no SLA, no offline use or prefetch) and raster labels that become unreadable when the map rotates heading-up. The TomTom IndiGO vector map already runs on this exact hardware ("Indigo Map 190.28.0", docs/icc-research-plan.md:43). That is good evidence the GPU copes with vector maps. **Phase 0 checks this on the car before any commitment.**

---

## 2. Map stack

### 2.1 Engine setup
- Dependency: `org.maplibre.gl:android-sdk-opengl:13.8.+`, pinned to an exact version. Do not use the `-globe` calendar-versioned line yet [J]. Use the OpenGL artifact, not Vulkan: it is smaller and does not depend on the Vulkan driver in an 8.1 vendor image (https://maplibre.org/maplibre-native/android/examples/data/rendering-engine/).
- **The Kotlin version must go up.** The 13.8.0 POM depends on kotlin-stdlib 2.2.10, and Nova uses Kotlin 2.0.21 [R]. Move to Kotlin 2.2.x (and the matching Compose compiler plugin) in Phase 0, and do it as its own commit.
- Do not use maplibre-compose: version 0.21 needs compileSdk 37.2+ (https://maplibre.org/maplibre-compose/getting-started/). Use `AndroidView`, as LiveMap does today.
- Use SurfaceView (the default), not TextureView. Call `setMaximumFps(30)`. Forward the lifecycle events.
- Use `LocationComponent` with the plain `LocationManager` engine (there is no Google Play services on the car). Better: feed it our **map-matched** position through `forceLocationUpdate`, so the puck sits on the road [J].

### 2.2 Style (the biggest lever for CPU and GPU) [J]
- Start from OpenFreeMap "dark" (47 layers) and "positron" (light), not "liberty" (111 layers) [R].
- Remove: the `ne2_shaded` hillshade raster, 3D buildings, POI icons below z15, landuse detail below z12, and house numbers while driving.
- Add our own layers: route casing and route line, upcoming-maneuver arrow, charging-stop symbols, an alternate route (dimmed), and a traversed-part mask.
- Host the style JSON ourselves (Worker or R2), so we can change it without an app release. Bundle a copy in assets so the map paints offline.
- Dark/light: switch the style on the existing theme signal (Android for Cars MR-1, https://developer.android.com/design/ui/cars/guides/app-types/navigation-apps). Do not use a colour-matrix filter.
- Attribution "© OpenMapTiles © OpenStreetMap contributors" stays visible (https://openfreemap.org/quick_start/).

### 2.3 Tile source and cost
- **Development and MVP: OpenFreeMap.** No key, commercial use allowed, no view limits. A downloaded area may be at most 3,000 tiles and 50 MB, with at most 4 parallel requests and a unique User-Agent (https://openfreemap.org/). It is run by one maintainer with no SLA, so it must not be our only production dependency [J]. Sponsor it.
- **Production: self-host the same schema** so the style does not change. OpenFreeMap publishes weekly planet builds in PMTiles/MBTiles under the MIT licence [R]. Alternatively, cut Protomaps regions with `pmtiles extract --bbox --maxzoom 14 --dry-run` (https://docs.protomaps.com/basemaps/downloads), but Protomaps uses a different schema and needs its own style.
- Serving: rclone the files to R2. Run the PMTiles Worker with the bucket bound as `BUCKET` on a custom domain. Default caching is `public, max-age=86400`. Cache misses can add 500 ms or more (https://docs.protomaps.com/deploy/cloudflare).

**Estimated cost of self-hosting** [J for sizes; prices from https://developers.cloudflare.com/r2/pricing/]

| Item | Estimate |
|---|---|
| Storage: Europe + North America at z14, about 35-40 GB (or a full planet at z14, about 80-100 GB [J]) | 40 GB × $0.0185 = about **$0.75 a month**. Planet: about **$1.85 a month** |
| Workers paid plan | **$5 a month**, includes 10M requests |
| R2 Class B reads (cache misses only) | $0.36 per million. 100 cars × about 2k tiles a day on misses ≈ 6M a month ≈ **$2** |
| Egress | $0 |
| **Total** | **About $8-10 a month** for a small fleet. Weekly refresh is a cron job to fetch, extract and upload |

---

## 3. Routing and guidance data

### 3.1 What navigation needs from RoutePlanner (request to the other workflow)
`RoutePlan` stays as it is for the copilot. Add a richer call next to it, **in `route/`, owned by the planner**:

```kotlin
// route/RoutePlannerApi.kt (planner-owned; proposal)
suspend fun planDetailed(ctx: Context, dest: PlaceOrText, from: Fix, opts: PlanOpts): DetailedPlan
suspend fun replan(ctx: Context, plan: DetailedPlan, from: Fix, socPct: Double, opts: PlanOpts): DetailedPlan

data class DetailedPlan(
  val summary: RoutePlan,              // unchanged copilot view
  val legs: List<Leg>,                 // one per charge stop + final
  val alternates: List<DetailedPlan> = emptyList(),
  val requestId: String, val createdAtMs: Long,
)
class Leg(
  val latE6: IntArray, val lonE6: IntArray,      // shape (polyline6 decoded), primitive arrays
  val cumM: FloatArray,                          // cumulative metres per shape point
  val speedKmh: FloatArray?, val maxspeedKmh: ShortArray?, // per edge; -1 unknown, 0 none
  val elevM: FloatArray?,                        // if elevation_interval used
  val maneuvers: List<Step>,
  val endStop: RoutePlanStop?,                   // null on final leg
)
data class Step(
  val type: Int, val modifier: String?, val beginIdx: Int, val lengthM: Float, val timeS: Float,
  val street: String, val ref: String?, val exit: String?, val roundaboutExit: Int?,
  val banner: String, val verbalAlert: String?, val verbalPre: String?, val verbalPost: String?,
  val lanes: List<LaneSet>,                      // per intersection with lanes, at shape idx
)
data class LaneSet(val atIdx: Int, val dirs: IntArray, val valid: Int /*bitmask*/, val active: Int)
```

Notes for the planner:
- **Charging stops are Valhalla waypoints of `type:"break"`.** This means no alternates for multi-stop routes, because Valhalla supports alternates only for routes with two locations (https://valhalla.github.io/valhalla/api/route/api-reference/).
- Request these Valhalla options:
  - `turn_lanes:true`, `banner_instructions:true`, `voice_instructions:true`, `language` = device locale, `units` from the car setting;
  - the filters `shape_attributes.speed_limit`, `speed`, `time`, `length` (the same set Ferrostar sends);
  - optionally `elevation_interval:30`, which may let the planner drop the separate open-meteo elevation call.
- **All HTTP goes to one configurable base URL** (the Ocean Live Worker). Never hardcode FOSSGIS (https://wiki.openstreetmap.org/wiki/FOSSGIS/Server/Policy).
- Parse on `Dispatchers.IO` with a streaming parser into the primitive arrays above. Do not keep the JSON tree in memory. A 500 km leg (about 30k points) is about 0.4 MB [J].

### 3.2 Server side (Ocean Live, not in the APK) [J]
- Path: Nova → Worker on the Ocean Live domain → origin.
- The Worker:
  - authenticates the box with its existing Ed25519 identity;
  - rate-limits per box;
  - fixes the request parameters;
  - caches identical requests for 60 s;
  - fails over on a 5xx or a timeout longer than 8 s.
- Our own Valhalla on a VPS with 8-16 GB RAM (Hetzner CX33 is about €8.49 a month [R]). Build the tiles on a temporary large box and refresh weekly. Measure peak memory on one region before choosing the size.
- Stadia Starter is $20 a month for about 50k routes and allows commercial use (https://stadiamaps.com/pricing/). It speaks the same API, so failover needs no app change.
- Do not use: the OSRM demo server (non-commercial, https://github.com/Project-OSRM/osrm-backend/wiki/Demo-server), ORS, or the GraphHopper free tier.

---

## 4. Architecture

### 4.1 Packages and classes
```
nav/
  NavGuidance.kt          (existing) Turn, Maneuver, NavGuidanceSource, NavNotifications
  NavSession.kt           object: the one app-scoped owner of an active trip (StateFlows)
  NovaGuidance.kt         object : NavGuidanceSource — maps NavSession state -> Maneuver for cluster/NavCard/bb
  NavSources.kt           picks active source: NovaGuidance if a trip is active, else NavNotifications
  guide/
    Matcher.kt            windowed projection onto the active leg (pure Kotlin, no Android)
    StepTracker.kt        current step, distance-to-maneuver, step advance
    OffRoute.kt           deviation detector + reroute debounce
    PromptScheduler.kt    when to say what (time/distance thresholds)
    LiveEnergy.kt         arrival-% recompute from real consumption
    DeadReckon.kt         along-route progress from CAN speed when GPS is bad
  map/
    NavMap.kt             single MapView host (lazy MapLibre init, lifecycle, style switch)
    RouteLayers.kt        GeoJSON sources/layers for route, traversed mask, stops, arrow
    Camera.kt             follow / overview / north-up; 1 eased update per fix
    Corridor.kt           offline corridor download (OfflineManager geometry region)
  voice/
    NavVoice.kt           TTS + audio focus ducking; uses existing VoiceTts.engineFor
  ui/
    NavScreen.kt          the tab: map + banner + lanes + ETA strip + controls
    ManeuverBanner.kt, LaneStrip.kt, EtaStrip.kt, DestinationSearch.kt (Park-only)
  trace/
    TraceRecorder.kt      NDJSON recorder (GPS + CAN speed + SoC) for tests
    TraceReplay.kt        LocationFeed implementation that replays a file
```

**Key rule (from the car UX report).** `NovaApp` is composed twice: once in `MainActivity` and once in the `DriveOverlay` window, and `hide()` destroys the overlay's composition. So **all trip state lives in `NavSession`** (an object, kept alive by `NovaService`), never in a ViewModel or in Compose state. Guidance, voice and cluster output continue while the overlay is hidden (Reverse, another app, Fisker home).

### 4.2 Threading [J]
| Work | Thread |
|---|---|
| GPS callbacks | A `HandlerThread("nav-loc")`. Move LiveMap's `requestLocationUpdates` off the main looper too |
| Matcher, step tracking, off-route, LiveEnergy | `val navDispatcher = Dispatchers.Default.limitedParallelism(1)`, one confined actor, so no locks. About 1 Hz, and each step is O(window). The target is under 2 ms per fix on the Atom |
| Route fetch and parse, corridor download | `Dispatchers.IO` |
| TTS | The TextToSpeech engine's own thread. Audio focus requests go through the main thread |
| Map camera and layer updates | Main thread, **at most once per fix**. Ease over the fix interval (1000 ms, linear). Update GeoJSON for the traversed mask only on step change, not every fix |
| Compose UI | Collects narrow `StateFlow` slices with `distinctUntilChanged`. Distance text is rounded to display steps (for example 10 m, or 0.1 km above 1 km), so a recomposition happens only when the visible text changes |

---

## 5. Plugging into RoutePlanner and EnergyModel

1. **Start a trip.** Call `RoutePlanner.planDetailed(dest, fix, opts{ reservePct, chargerPrefs })`. `NavSession.start(plan)`.
2. **Charging stops** are leg boundaries. On arrival at a stop (within 60 m and speed under 5 km/h, or gear in P), guidance changes to "Charging" and shows the target % and minutes from `ChargeCurve.minutesToCharge`. When the car departs (SoC rising and then driving), the next leg begins. If the actual departure SoC differs from the plan by more than 3 points, call `replan` with the real SoC.
3. **Live arrival % while driving** (`LiveEnergy`), every 1 km or 30 s:
   - `predRemaining = EnergyModel.predict(segmentsFrom(matchedIdx → legEnd), fit)`. Build the segments from the leg's `cumM`, `speedKmh` and `elevM`, with the cached temperature and wind from the plan.
   - Bias from real consumption on this trip:
     - `obsWh` = pack energy used since the trip start, from Hub SoC × usable kWh. Prefer integrated power if Hub exposes HV current and voltage.
     - `predWh` = the model's prediction for the stretch actually driven.
     - `k = (obsWh + n0·predWh0) / (predWh + n0·predWh0)` with `n0` = 5 km worth of energy (shrinks toward 1), clamped to 0.75-1.35 [J].
   - `arrivalPct = socNow − k·predRemaining.kwh/usableKwh·100`. Show a ± band from `predRemaining.sdKwh`.
   - Triggers:
     - **Arrival at the next stop or the destination drops below the reserve (default 10%)**: a non-blocking alert "Battery tight: add a charging stop?" with one tap or voice "yes". That calls `replan(...)` with the current SoC and the bias `k` passed into `PlanOpts`, so the planner uses the corrected consumption.
     - **The surplus at a stop exceeds 15 points**: suggest skipping or shortening that stop. Only offered, never automatic.
   - At trip end, feed the trip to the existing `EnergyModel.fit` path as `TripObservation` data (already in the planner's domain; navigation just hands over the trace summary).

---

## 6. Map matching and rerouting

**Matcher** (on-device, active leg only) [J]:
- Search a window around the last matched shape index: from 50 m behind to 300 m ahead, widened to 1 km after a gap.
- Score each candidate segment by `d_perp² / σ²` plus a heading penalty. Use the GPS bearing only above 3 m/s. σ is `max(accuracy, 5 m)`.
- Progress is monotonic, with a small backward tolerance of 15 m. A U-turn shows up as off-route.
- Discard fixes with accuracy worse than 50 m. In that case keep the progress going from CAN speed (`DeadReckon`) for up to 60 s or 2 km (tunnels, garages).
- Snapped position and bearing feed the puck and the camera.

**Step advance.** Advance when the matched progress passes `step.beginIdx` of the next step. As a fallback, advance when within 20 m and the bearing has changed by more than 30° toward `bearing_after`.

**Off-route.** The perpendicular distance is over `max(40 m, 2·accuracy)` for 5 s, **and** the heading disagrees with the segment by more than 45°, or the distance is over 100 m. The first 30 s after a reroute and parking-lot speeds under 10 km/h are excluded [J].

**Reroute.**
- Call `RoutePlanner.replan(from = matched-or-raw fix with bearing, soc = live)`. Pass the bearing so Valhalla does not send the car into a U-turn (`heading` on the origin location).
- Keep the old route drawn, dimmed, until the new one arrives. Say "Rerouting" once.
- Back-off: at most one request per 10 s, giving up after 3 failures with "No connection: keep following the road". Retry when the network returns.
- **Return to the route**: if within 25 m of the old route ahead for 5 s while a reroute is in flight, cancel it.

---

## 7. Lane guidance UI

- Source: Valhalla `lanes[]` per intersection (bits: 2 through, 8 left, 64 right, 256 reverse, 512/1024 merge left/right; `valid` = allowed for this route, `active` = preferred) (https://valhalla.github.io/valhalla/api/route/api-reference/).
- Show the strip under the maneuver banner:
  - from 2 km before a motorway maneuver, or 500 m in town;
  - only when at least one lane is not valid (otherwise it adds nothing);
  - hide it after the maneuver.
- Draw each lane as a vector arrow in a single Compose `Canvas`. Cache the paths per direction mask with `drawWithCache`. Valid lanes are full contrast and invalid lanes are at 35% alpha. Lanes are at least 36 dp and the strip is at most 200 dp tall (Android for Cars navigation template, https://developers.google.com/cars/design/create-apps/apps-for-drivers/templates/navigation-template).
- Cluster: send a compact lane summary (string or bitmask) through `NovaGuidance` so `ClusterScreen` can show it later. Phase 2.

---

## 8. Voice prompts

- **Text:**
  - Use Valhalla's `verbal_transition_alert_instruction`, `verbal_pre_transition_instruction` and `verbal_post_transition_instruction` (or OSRM-format `voiceInstructions`), already localised with `language` and `units`.
  - Nova adds only "Rerouting", the battery alerts and charge-stop lines, in strings.xml.
- **Timing** (`PromptScheduler`, based on time to the maneuver at current speed) [J]:
  - Alert at about 2 km on motorways (above 90 km/h), 1 km on roads at 50-90 km/h, and 300 m in town.
  - Pre-transition prompt at about 8-12 s before the maneuver, not less than 40 m.
  - Post-transition ("continue for 12 km") after the turn, when the next step is more than 2 km away.
  - Merge two prompts when maneuvers are less than 10 s apart, using `verbal_multi_cue`.
  - Each prompt is spoken at most once per step.
- **Audio:**
  - Use the existing `VoiceTts.engineFor` (eSpeak preferred on the ICC).
  - Request `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` with `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`, so media ducks and car chimes are not masked.
  - Mute toggle on screen and by voice. Muting persists per trip, and the battery alerts are still spoken.
  - The TTS engine is warmed when guidance starts, not at Nova start.

---

## 9. Offline corridor cache

- Once a route is accepted, `Corridor` builds a buffered LineString and downloads an `OfflineGeometryRegionDefinition`:
  - buffer 1.5 km at z12-14, 5 km at z10-11;
  - z15+ overzooms;
  - a few ring tiles at each stop and the destination.
- Runs on IO at low priority and pauses while the map is rendering heavily (zooming).
- With OpenFreeMap, split it into pieces of at most 3,000 tiles and 50 MB, with at most 4 parallel requests (their rule). With our own R2 there is no limit.
- Also persist, in `filesDir/nav/` (small files): the `DetailedPlan` (protobuf or compact JSON), the stop list and the style JSON. If Nova restarts mid-trip (LMK kill, or a Grants restart), `NavSession` resumes from the file and the current fix.
- Limits:
  - ambient cache 50 MB (the MapLibre default);
  - corridor regions capped at 150 MB in total, oldest first;
  - regions deleted 7 days after the trip;
  - a "Downloaded areas" list in Settings, Park only.
- Out of scope for now: offline routing on the car (would need a Valhalla graph on the device) [J]. When the network is gone the route is already in hand, and only rerouting fails.

---

## 10. Voice-copilot hooks

| Utterance | Today | Change |
|---|---|---|
| "Navigate to X" (`NavigateElsewhere(place)`) | Replies `ONLY_CHARGERS` | Call `planDetailed`. Speak "X, 312 km, 3 h 40 with one 20-min stop, arrive 34%. Start?" On "yes" or a tap, `NavSession.start` |
| "Navigate to a (fast) charger" (`NavigateToCharger`) | Sends a `geo:` intent to an external app | Use the in-app route when the user setting "Use Nova navigation" is on. Otherwise behave as today |
| "Add a charging stop" (new) | none | `replan(opts.forceStop=true)`. Speak the chosen charger and the new arrival % |
| "Stop navigation" / "Cancel route" (new) | none | `NavSession.end()`. This is the only way, besides the End button, to end guidance (Back does not end it) |
| "How much battery when I get there?" (new) | none | Speak `LiveEnergy.arrivalPct` with its band |
| "Mute or unmute directions", "Show the whole route" (new) | none | Toggle mute, or Camera.overview for 10 s |

- The copilot's `plan_route` tool keeps using `RoutePlannerApi.plan`. Add a `start_navigation(destination)` tool that goes through the same confirmation step.
- Positions stay on the car (same rule as `RoutePlan`).
- The floating mic button (`BackButtonService`) is the main way to start a route while driving.

---

## 11. Car-safety rules

The gate is `Driving.parked(v)`: gear P, with an unknown gear treated as moving. This matches the NHTSA definition (78 FR 24817, https://www.govinfo.gov/link/fr/78/24861). Add `Driving.mayType(v)` and `Driving.mayBrowse(v)` as pure functions with unit tests.

**When not parked:**
- No text field or keyboard. Destination search is **removed from the composition**, not just hidden, and focus is cleared when the car leaves Park. This matters because the drive overlay window is focusable (`icc/DriveOverlay.kt`), so the car's own lock does not protect Nova.
- Destinations only by voice, Recents or Favourites (at most 3 items, no scrolling).
- No satellite or 3D imagery, no POI photos, no web views, no marquee text (truncate instead).
- No modal over the maneuver banner. Menus at most 2 taps deep. Pinch and pan are never required.

**Always:**
- The banner stays while a route is active.
- Reverse always shows the camera. Navigation keeps running and speaks, and the overlay comes back on the Nav tab.
- Prompts use ducking, never exclusive focus.

**Legibility and timing:**
- Map text at least 24 dp, icons and markers at least 36 dp (https://developer.android.com/design/ui/cars/guides/app-types/navigation-apps).
- Every glance readable in under 2 s. Response to a touch within 250 ms.

**Park-only setup:** location permission, choosing offline areas, and settings.

---

## 12. Layouts

**Portrait 1080×1920** (the main one):
- Top: a full-width maneuver banner at about 18% of the height, containing the arrow, the distance (large) and the street (one line, truncated). The lane strip sits directly below it when lanes are shown.
- Map: the car marker at about 70% of the height, horizontally centred, heading-up while following.
- Bottom: the ETA strip (arrival time, remaining time and km, **arrival % with its band**, next stop). It also holds the End button, which asks for confirmation.
- Map controls (recentre, mute, overview) sit in the passenger-side bottom corner.
- **No controls in the driver-edge column between about h/2 − 120 dp and h/2 + 240 dp** (the floating mic, back, home and swap buttons). The screen reads the saved positions from the `back_button` prefs to stay clear of them.

**Landscape:**
- A left or right panel, on the driver side, at 34% of the width, with the banner, lanes and ETA stacked.
- The map takes the remaining 66%, with the car at about 65% of the height and offset toward the panel.
- The floating buttons stay on the driver edge, so the panel content keeps clear of the same vertical band.

**Home and cluster:**
- The Home `NavCard` shows the next maneuver plus a small static map snapshot. It is not a second live MapView.
- The cluster already renders `Maneuver` in DRIVE mode through `NovaGuidance`.

**One MapView only**, owned by `NavMap`. The Home card uses a snapshot from `MapSnapshotter`, taken at most every 60 s and only while Home is visible.

---

## 13. APK size, memory and startup budget on the ICC

| Item | Budget, or [J] estimate |
|---|---|
| MapLibre x86_64 only for the ICC flavours (drop arm64, as the speed report proposes) | libmaplibre.so 11.45 MB, about 3.9 MB gzip, plus 0.8 MB classes → **about +5 MB APK** [R]. Package native libraries uncompressed (`useLegacyPackaging=false`), so the .so is mapped from the APK rather than extracted into a second copy |
| Transitive dependencies: okhttp, timber, turf, gestures | about 1 MB of dex before R8. Shrinkable with R8 (speed item 2) |
| osmdroid removed | −about 1 MB dex |
| Guidance engine (Kotlin) | under 150 KB of dex |
| **Cold start of Nova** | **+0 ms.** No MapLibre class or .so touched before the first frame. `MapLibre.getInstance()` runs when the Nav tab is first opened, or 5 s after the first frame if a trip is being resumed |
| Nav tab: open to first map frame | **≤ 1.5 s** cold, ≤ 300 ms warm (the MapView is kept) |
| Map frame rate | Capped at 30 fps. The target is P90 frame time under 40 ms while following, with jank (frames over 50 ms) under 5% |
| Memory with the map visible | **≤ +60 MB PSS** in total (native GL buffers, tile cache, Java). Check with `dumpsys meminfo org.oceanlive.nova` |
| Memory with guidance running and the map hidden | **≤ +10 MB.** On `onTrimMemory(TRIM_MEMORY_UI_HIDDEN)` or `RUNNING_LOW`, destroy the MapView and keep only `NavSession`, which is about 1 MB of primitive route arrays |
| Guidance CPU | under 2% of one core at 1 Hz. Map while following, at 1 eased camera move per second: the target is under 25% of one core [J, measure] |
| Disk | Ambient cache 50 MB plus corridors up to 150 MB, plus small trip files |

---

## 14. Phased build plan

**Phase 0: spike and gates (about 3-4 days)**
- On the car, record:
  - `getprop ro.opengles.version` (need 196608 or higher);
  - `dumpsys SurfaceFlinger | grep GLES`;
  - meminfo headroom.
- Throwaway branch: Kotlin 2.2 bump plus MapLibre 13.8 OpenGL. Draw the trimmed OpenFreeMap dark style at 1080×1920 and follow a replayed trace.
- Measure fps, PSS, the .so load time and the APK size.
- **Gate:** ES ≥ 3.0, P90 under 40 ms, PSS under 60 MB. If it fails, use MapLibre 10.x (ES 2.0) or VTM.
- Agree the `planDetailed`/`replan` contract with the planner workflow.

**Phase 1: MVP**
- `NavSession` and `NovaGuidance`, with source switching so the cluster, NavCard and bb pick it up for free.
- `NavMap` (lazy, single), route line and traversed mask, follow camera.
- Next-turn banner and ETA strip with **arrival %**.
- Voice prompts through Valhalla verbal texts with ducking.
- Voice "navigate to X" with confirmation, and "stop navigation".
- Destination entry in Park only.
- Basic off-route detection: say "off route" and offer a manual reroute.
- `TraceRecorder` shipped behind a developer toggle.
- osmdroid stays for the Home card until Phase 2.

**Phase 2**
- Lane strip and lane summary on the cluster.
- Automatic debounced rerouting with return-to-route.
- DeadReckon from CAN speed.
- LiveEnergy bias and the "add a charging stop?" flow, plus the stop arrival and departure state.
- Remove osmdroid. Home card uses the snapshot.

**Phase 3**
- Offline corridor download and trip resume after process death.
- Self-hosted tiles on R2 (after the owner approves).
- Maxspeed display, which already arrives in the annotation.

**Phase 4**
- Alternates (single-leg routes only) as dimmed lines, with a tap or voice "take the faster one".
- Overview mode.
- Light/dark style polish.
- Evaluate Ferrostar if the trace metrics are poor.

---

## 15. Test plan

**Recorded traces** (NDJSON, one line per fix: t, lat, lon, accuracy, bearing, speed, CAN speed, gear, SoC, plus optional HV power):
- Record them with `TraceRecorder` on the owner's car.
- Store them in `app/src/test/resources/traces/`, kept small: thinned to 1 Hz and gzipped, under 200 KB each.
- The set should cover:
  1. city grid with close turns;
  2. motorway exit with lanes;
  3. multi-lane roundabout;
  4. tunnel longer than 1 km (GPS loss);
  5. multi-storey car park (exit with a GPS jump);
  6. a deliberate wrong turn and a detour;
  7. a U-turn;
  8. parallel roads (frontage road beside a motorway);
  9. a stop at a charger mid-trip;
  10. a cold, windy motorway drive (energy bias);
  11. a drive in landscape orientation.

**JVM unit tests.** `TraceReplay` feeds the pure `guide/` classes, together with a recorded route response for each trace (fixture JSON). Assert:
- wrong-step rate under 1% of fixes;
- no missed maneuver;
- off-route false positives: 0 on clean traces;
- reroute detected within 8 s on trace 6;
- step-advance timing within 2 s of truth;
- prompt timing errors within ±3 s;
- arrival-% error at the destination within ±3 points after the bias settles (trace 10).

**Pure-function tests:** `Driving.mayType` and `Driving.mayBrowse`, lane bitmask decoding, the prompt-merging rules, the polyline6 decoder, and the `LiveEnergy` clamp.

**Compose UI tests:**
- the search field is absent when not parked, and focus is cleared on the change from P to D;
- the banner is present while a route is active;
- layouts at portrait and landscape sizes never place controls in the floating-button band.

**On the car (manual plus scripted ADB):**
- `adb shell dumpsys gfxinfo org.oceanlive.nova framestats` while following for 5 minutes;
- `dumpsys meminfo` with the map on, the map hidden, and after `TRIM_MEMORY_UI_HIDDEN`;
- `top -m 10` for CPU;
- a perfetto/atrace capture of opening the Nav tab;
- cold start time unchanged with navigation installed (`am start -W`, compared with and without);
- Reverse mid-trip (guidance continues and the screen comes back), process kill mid-trip (resume works), and loss of network mid-trip.

**Server:** Worker failover tests (origin down → Stadia → FOSSGIS), the rate limit, and requests rejected without a valid box signature.

---

## 16. Open questions for the owner

1. **Self-hosted tiles on R2:** approve about $8-10 a month (R2 storage plus the $5 Workers plan) and a weekly refresh job? Which regions: Europe plus North America only, or the planet?
2. **Own Valhalla server:** approve a VPS of about €10-20 a month plus a weekly graph build, and Stadia Starter ($20 a month) as a paid fallback? Or start with Stadia only?
3. **Kotlin 2.2 bump** (needed by MapLibre 13.8). Is it acceptable as its own change before navigation work starts?
4. **Drop arm64 from the ICC builds and turn on R8** (speed report items 2 and 9). This pays for MapLibre's size, and more.
5. **Default navigation choice:** should "navigate to" and charger routing use Nova's own navigation by default, or keep handing off to Google Maps or Waze unless the owner opts in?
6. **Reserve %** at chargers and the destination (proposed 10%), and whether Nova may **suggest** an extra stop automatically, or only when asked.
7. **Units and language:** from the car setting, or from the Android locale?
8. **Sponsorship of OpenFreeMap** while it is in use?
9. **Trace recording:** may the developer-toggle `TraceRecorder` store raw GPS on the car? It stays local and is never uploaded unless the owner exports it.
10. **Cluster lane display:** worth adding to `ClusterScreen` in Phase 2, or keep the cluster to the arrow and distance?

---

# Critique (to apply in the build)

ADVERSARIAL REVIEW: Nova in-app navigation spec (ICC)

Scope: I checked the spec against the repo (read-only) and web sources. I edited nothing. The scratch directory /tmp/claude-0/-home-user/f01c34da-67e6-56bb-8ad7-9810408d0b38/scratchpad/navdesign/ is empty; temporary downloads were deleted. [J] marks my judgement. Note: the spec I received stops partway through section 9 ("...(their rule). W"), so sections 10 onward (phases, section 11 budgets) are missing and could not be reviewed. Get the full text before sign-off.

== A. Wrong or unsupported facts (with corrections) ==

A1. MapLibre version and Kotlin bump: the bump can be avoided. The spec is right that 13.8.0 exists, has minSdk 23 (AAR manifest) and depends on kotlin-stdlib 2.2.10 (https://repo1.maven.org/maven2/org/maplibre/gl/android-sdk-opengl/13.8.0/android-sdk-opengl-13.8.0.pom). But the stdlib requirement changes between minor versions:
- android-sdk-opengl 13.0.2 and 12.3.1 depend on kotlin-stdlib 2.0.20.
- Every version from 13.1.0 onward depends on 2.2.10 (checked from the POMs under https://repo1.maven.org/maven2/org/maplibre/gl/android-sdk-opengl/).
- The repo is on Kotlin 2.0.21 (android/build.gradle.kts:4-5).
Correction: pin 13.0.2 for Phase 0 and keep Kotlin where it is. Treat the Kotlin 2.2 move as optional later work, not a requirement.

A2. "Use the OpenGL artifact, it is smaller" is misleading. The 13.8.0 AAR is 15.9 MB. Its x86_64 libmaplibre.so alone is 11.45 MB uncompressed (it also carries x86 11.2 MB, arm64 11.1 MB and armv7 8.1 MB). Correction:
- The ICC build must filter ABIs to x86_64 only (`ndk { abiFilters += "x86_64" }`, or splits). Otherwise the APK grows by about 40 MB.
- Keep native libraries uncompressed and page-aligned (no legacy packaging; minSdk 26 allows this), so the .so is mmapped and not extracted.
- Budget about 12 MB of APK size and about 10-15 MB of resident native code in section 11 [J].

A3. Fallback "MapLibre 10.x (GLES 2.0)". The MapLibre 11.0.0 release notes say 11.x needs OpenGL ES 3.0 and that devices without it should stay on 10.x (https://newreleases.io/project/github/maplibre/maplibre-native/release/android-v11.0.0). 10.x is the old `org.maplibre.gl:android-sdk` artifact with a different API and no updates. Apollo Lake HD Graphics 500 runs ES 3.x under Mesa [J]. The real risk is the vendor EGL in the IndiGO image, so Phase 0 must log GL_VERSION and GL_RENDERER on the car. If the car reports ES 2.0, treat 10.x as a dead end: move to Mapsforge/VTM or drop vector maps, rather than plan on 10.x.

A4. OpenFreeMap planet builds are not "PMTiles/MBTiles under the MIT licence". The README says the weekly planet downloads come as Btrfs and MBTiles (https://github.com/hyperknot/openfreemap). Corrections:
- Converting to PMTiles is an extra step in the pipeline (`pmtiles convert`).
- MIT covers OpenFreeMap's code only. The tile data is OpenStreetMap data under ODbL (https://www.openstreetmap.org/copyright), and the OpenMapTiles schema needs "© OpenMapTiles" attribution.
- ODbL share-alike may apply to derived databases, for example if we ship modified tiles [J].

A5. OpenFreeMap offline terms conflict with section 9. Confirmed terms (https://openfreemap.org/):
- commercial use: yes;
- each download at most 3,000 tiles and 50 MB, with at most 4 parallel requests and a unique User-Agent;
- larger areas "can be saved as several separate downloads, each started by the user";
- "I don't offer SLA guarantees".
Section 9 starts the corridor download automatically when a route is accepted, and splits it into pieces with no user action per piece. That breaks "each started by the user". Correction: while on OpenFreeMap, corridor download must be an explicit driver action, one per piece, or off. Turn automatic corridor caching on only against our self-hosted PMTiles.

A6. Cloudflare costs (https://developers.cloudflare.com/r2/pricing/):
- Storage is $0.0185/GB-month in the current table. The page says the price rises from $0.015 on 1 Jan 2027, and existing pay-as-you-go subscriptions keep $0.015 until 15 Mar 2027.
- The free tier (10 GB-month storage, 1M Class A, 10M Class B per month) is missing from the spec. At 6M misses a month, Class B costs about $0, not $2.
- Workers: $5 a month includes 10M requests, then $0.30 per million (https://docs.protomaps.com/deploy/cloudflare). Every tile request counts against the 10M, cache hits included, because the Worker runs on each request. At 100 cars × 2k tiles a day ≈ 6M a month that still fits.
- Corrected total: about $5-7 a month, not $8-10.
- Also from the Protomaps doc: the cache works only on a custom domain (not workers.dev), and the "500 ms or higher" figure describes R2 latency in general, not specifically "cache misses add 500 ms".

A7. Mixed Valhalla formats (most important technical bug). The spec asks for `format=osrm` but models Valhalla-native fields. In OSRM format, Valhalla emits:
- lanes as `intersections[].lanes[] { indications: [strings], valid: bool, active: bool, valid_indication }`;
- `voiceInstructions[].announcement` and `bannerInstructions` (source: valhalla src/tyr/route_serializer_osrm.cc, lines about 667-677, 1502, 1887-1907; https://github.com/valhalla/valhalla).
The bitmask values (2 through, 8 left, 64 right, 256 reverse, 512/1024 merge) and `verbal_transition_alert/pre/post_instruction` and `verbal_multi_cue` exist only in the native `valhalla` JSON (https://valhalla.github.io/valhalla/api/route/api-reference/). `Step` (verbalAlert/Pre/Post), `LaneSet(dirs IntArray, valid/active bitmask)` and the use of `verbal_multi_cue` in section 8 cannot be filled from an OSRM-format response.
Correction: choose one format.
- Native: lane bitmasks, verbal_*, multi_cue, elevation.
- OSRM: Ferrostar-compatible. Map the indication strings to bits and drop multi_cue.
Whether `elevation_interval` output appears in OSRM format is unverified. Test it before dropping the open-meteo elevation call.

A8. Alternates. The source says "Alternates are not yet supported on multipoint routes (more than 2 locations)" and also not on time-dependent routes. The spec ties the limit to `type:"break"`; the real cause is having more than 2 locations, of any type. Also add: setting `date_time` (planned departure) also turns alternates off. `heading_tolerance` defaults to 60°, so pass `heading` plus a tighter tolerance on reroute [J].

A9. Lane strip sizes. The Android for Cars navigation template gives "maximum height of 200dp" only for junction images, and no dp size for lane images (https://developers.google.com/cars/design/create-apps/apps-for-drivers/templates/navigation-template). Mark "lanes at least 36 dp" as [J].

A10. MR-1 is cited to the wrong page. MR-1 ("draw a light-themed or dark-themed map when instructed") is in the car app quality guidelines (https://developer.android.com/docs/quality-guidelines/car-app-quality), not the design page the spec cites.

A11. Confirmed as stated:
- maplibre-compose needs compileSdk 37.2+ (https://maplibre.org/maplibre-compose/getting-started/); the repo is on compileSdk 35.
- osmdroid was archived on 20 Nov 2024, last release 6.1.20; the repo uses 6.1.18 (https://github.com/osmdroid/osmdroid).
- Stadia Starter: $20 for 1M credits, standard routing costs 20 credits, so 50k routes; commercial use allowed (https://stadiamaps.com/pricing/).
- OSRM demo server: "reasonable, non-commercial", at most 1 request/s (https://github.com/Project-OSRM/osrm-backend/wiki/Demo-server).
Unverified: the FOSSGIS terms page (https://www.fossgis.de/arbeitsgruppen/osm-server/nutzungsbedingungen/) blocked automated access (Anubis), so "valhalla1, 1 request/s" is [R]/unverified. Keep FOSSGIS out of the production failover chain entirely, not even as an "emergency" fallback [J].

== B. Terms that forbid or limit this use ==

B1. Stadia: "Results may be stored temporarily on any plan; persistent storage requires Standard or higher" (https://stadiamaps.com/pricing/). The 60 s Worker cache is fine. Keeping route geometry in trip traces for `EnergyModel.fit` or TraceRecorder could count as persistent storage on Starter [J]. Either store only our own GPS trace, or budget for Standard ($80). Stadia also needs its api_key and its own endpoint path, so the Worker must rewrite requests. "No app change" holds only if the Worker normalises the response [J].

B2. The other workflow's planner is described as using "a public Valhalla/OSRM instance". The OSRM demo is non-commercial and FOSSGIS is restricted. Tell the planner workflow that its production base URL must be the Ocean Live Worker too. Otherwise the spec's "Never hardcode FOSSGIS" rule is broken one package over.

B3. OSMF tile policy and osmdroid: the spec is correct to remove osmdroid (https://operations.osmfoundation.org/policies/tiles/). Until MapLibre lands, LiveMap keeps breaking that policy for a commercial fleet.

B4. Privacy contradiction with the existing contract. route/RoutePlannerApi.kt says "Positions stay on the car (the copilot never sends them to the server)". Server-side routing through the Ocean Live Worker sends origin, destination and reroute fixes to Ocean Live, and then to Stadia or our VPS. The spec must say so plainly, and the Worker must not log coordinates (only hashed box ID, latency and status). Update the doc comment through the planner owner [J; GDPR, Ocean sold in the EU].

== C. GPU / RAM / CPU limits on the ICC (item 9) ==

C1. Two compositions can mean two map surfaces. NovaApp is composed in MainActivity and in the DriveOverlay window. "Only ever one map surface" needs an explicit owner: a single MapView held by NavMap and attached to only one host at a time.
- `hide()` destroys the overlay composition, which calls MapView.onDestroy and loses the GL context. Showing it again then reloads the style, glyphs and tiles, which is slow on the Atom.
- Keep the MapView alive across hide/show (detach, onStop), or accept the reload and measure it.
- SurfaceView z-order inside an overlay window must be tested in Phase 0 [J].

C2. A 30 fps cap plus a 1 s linear ease on every fix means the map renders constantly at 30 fps for the whole drive. That is a sustained GPU and CPU load and a thermal risk on a fanless Atom [J].
- Use about 20 fps while following and 30 fps only during gestures.
- Cap LocationComponent's own animator (`setMaxAnimationFps`). Its puck animation runs separately from setMaximumFps [J, check the API on the pinned version].
- Measure with `dumpsys gfxinfo` and track CPU temperature over a 30 min replay.

C3. GeoJSON cost. Calling `setGeoJson` with a 30k-point LineString re-tiles it (geojson-vt) every time.
- Simplify the route line (Douglas-Peucker, about 5 m) before upload.
- Draw the traversed part with `lineMetrics` plus `line-gradient` stops instead of re-uploading geometry. Check that the pinned MapLibre supports this [J].
- Never update GeoJSON per fix (the spec already says this for the mask; apply it to the arrow as well).

C4. Memory controls missing from the spec [J]:
- Turn off tile prefetch: `setPrefetchZoomDelta(0)` / `prefetchesTiles(false)`.
- Set the ambient cache size explicitly (OfflineManager).
- Consider a pixelRatio below the device density to cut fill rate at 1080x1920.
- Drop the style, sprite and glyph memory when the nav tab has been hidden for more than N minutes.
- Section 11 should state targets for PSS (for example under 120 MB extra while navigating) and native heap, measured with `dumpsys meminfo`.

C5. Parsing. "Streaming parser" on Android means `android.util.JsonReader` (org.json builds a full tree). Size check: 30k points × (4+4+4+4+2+4 bytes) ≈ 0.66 MB, not 0.4 MB, plus Step strings. Nested `alternates: List<DetailedPlan>` doubles that. Hold only the active leg's arrays and summaries of the alternates [J].

C6. Compile ahead of time / cold start (item 9) [J]:
- Lazy native loading is right. Also keep MapLibre classes out of the default composition, so NavScreen is never the first tab.
- Add a Baseline Profile covering the nav paths.
- With no Play Store, profiles arrive only through ProfileInstaller, and compilation then waits for the device's idle dexopt, which a car that sleeps may rarely run. Phase 0 should check `dumpsys package dexopt` for Nova on the car.

== D. Missing safety rules ==

The ICC runs TomTom IndiGO on AAOS, so the AAOS car-app rules apply in spirit (https://developer.android.com/docs/quality-guidelines/car-app-quality):

D1. NF-5: do not give turn-by-turn guidance, voice or cluster output while another navigation app (the built-in TomTom) is guiding. NavSources must arbitrate when both are active: if NavNotifications sees a live foreign maneuver, Nova either stays silent or asks once whether to stop its own guidance. The spec only covers "no trip, so use NavNotifications".

D2. NF-7 test-drive mode. TraceReplay covers it, but it must be impossible to start while moving, and the screen must clearly mark simulated guidance.

D3. NF-4 / NF-9: send next-turn data to the cluster, and draw only map content there. The spec defers lanes to the cluster until Phase 2, which is fine, but the next-turn data itself should be in the MVP.

D4. DD-1: the navigation audio channel is for navigation prompts only. Battery alerts are acceptable. Do not route other Nova TTS (copilot chatter) through USAGE_ASSISTANCE_NAVIGATION_GUIDANCE.

D5. Driver-distraction rules to add [J]. The NHTSA visual-manual guidelines set about 2 s per glance and 12 s in total per task (verify and cite before publishing).
- No text entry and no scrolling lists while moving. Destination by voice only.
- No modal dialogs while moving. "Battery tight" and "skip stop" must be non-modal, time out, and be answerable by voice.
- Map pan or zoom while moving must auto-recentre after about 10 s, and the map needs a pan button (the template's MUST).
- Use AAOS CarUxRestrictions if IndiGO exposes them; otherwise use gear and speed from Hub.

D6. Degraded-state honesty:
- Show an explicit "GPS lost / estimating" state while dead-reckoning.
- After 60 s or 2 km, stop announcing maneuvers instead of guessing.
- If the route is stale or the network is down, say so. Never show stale guidance with full confidence.

D7. Speed limits from OSM `maxspeed` are often wrong or missing. Label them as advisory, never style them like an official ISA sign, and show "unknown" instead of guessing [J].

D8. Never cover ADAS or Fisker system warnings, and give car chimes priority. Respect a phone call: ducking under an active call needs its own rule.

D9. Show a first-use disclaimer and keep a voice "stop navigation" command.

D10. Routing options: pass the Ocean's EV-appropriate costing options (avoid ferries or unpaved roads per the driver's settings) [J].

== E. Unrealistic phases and plan risks ==

E1. Section 10 (phases) is missing from the text received, so it cannot be reviewed.

E2. Scope [J]. The spec bundles all of this into one launcher roadmap: an in-house Kotlin guidance engine, a Worker with failover, a self-hosted Valhalla VPS, a weekly planet PMTiles pipeline (MBTiles to PMTiles conversion), corridor offline downloads, lanes, multi-cue voice, LiveEnergy bias and alternates. A realistic MVP is:
- live OpenFreeMap with the bundled style;
- the Worker in front of Stadia Starter (the Worker can drop out later);
- banner, voice, reroute, and next-turn to the cluster.
Defer self-hosted tiles and Valhalla, lanes, offline corridor and alternates to later phases, each gated on measured need.

E3. Phase 0 must be a go/no-go on the car before any Kotlin, Worker or style work:
- GL_VERSION, GL_RENDERER and EGL config;
- free RAM (ActivityManager.MemoryInfo);
- MapLibre 13.0.2 rendering OpenFreeMap dark at 1080x1920 while following a replayed trace for 30 minutes: fps, PSS, CPU temperature;
- SurfaceView inside the DriveOverlay window;
- cold-start impact, measured with nav code present but not loaded.
The claim that IndiGO's vector map proves the GPU copes is weak evidence: IndiGO has vendor-tuned rendering and its own memory budget [J].

E4. Coordination with the other workflow. The planner may pick OSRM, which has no lane validity data, no verbal_* fields and no elevation. Agree the format before the planner ships `planDetailed`/`replan` (see A7). The planner owns route/, so these are requests, not edits.

E5. Self-hosted Valhalla: measure building and serving one region before promising weekly planet refreshes on an 8 GB CX33 [J].

Sources: the URLs given inline above.
