# Nova speed plan for the Fisker Ocean ICC

This is read-only work. I edited, committed and pushed nothing, and I created no scratch files. File paths are relative to `android/app/` unless written out in full. **[J]** marks my own judgement, and every gain figure is an estimate. No device was available, so the whole point of Phase 0 is to replace these estimates with numbers from the car.

**Targets (item 9):**
- Cold start under 2 s, measured as process start to first frame, and to "fully drawn" with Home populated.
- About 60 fps with Motion on, and no recompose-per-frame anywhere on screen.
- Less memory, measured as PSS from `dumpsys meminfo`.
- A smaller APK. It is 41.8 MB today, and that cost is paid on every update.

**How to verify on the car.** Every check below is a shell command you can run from Nova's own ADB shell. That is Settings, Developer options, then Developer tools, then the ADB tools command box (`ui/AdbScreen.kt:65`, which uses `LocalAdb.exec`). The same commands also work over the ICC ADB relay. The Performance panel in section 5 runs the important ones for you.

**Baseline commands (run each one 3 times; use the median):**
```
# cold start (Nova is HOME, so the system relaunches it; -S force-stops first)
am start -S -W -n org.oceanlive.nova/.ui.MainActivity      # read TotalTime / WaitTime
logcat -d -s ActivityManager | grep -E "Displayed|Fully drawn" | tail -3
# compile state
dumpsys package dexopt | grep -A3 org.oceanlive.nova     # want status=speed (or speed-profile)
# frames (reset, use the screen for 30 s with Motion on, then read)
dumpsys gfxinfo org.oceanlive.nova reset ; dumpsys gfxinfo org.oceanlive.nova | head -30   # Janky frames %, 90th/95th/99th pct
# memory
dumpsys meminfo org.oceanlive.nova | head -40             # TOTAL PSS, Native Heap, Graphics, Code
dumpsys meminfo | grep -iE "webview|sandboxed"            # the WebView renderer process is counted separately
```
Sources:
- `am start -W` and "Displayed" / "Fully drawn": https://developer.android.com/topic/performance/vitals/launch-time
- `gfxinfo`: https://developer.android.com/training/testing/performance
- `meminfo`: https://developer.android.com/studio/command-line/dumpsys#meminfo

---

## Status (first build of this plan)

Done, not yet measured on the car:
- **P0 Performance panel and start-up marks.** Settings, Developer options, Developer tools, Performance (`ui/PerformancePanel.kt`, data in `perf/Perf.kt`, pure parts in `perf/PerfMath.kt` with `PerfMathTest`). It shows process start → onCreate → first frame → Home drawn (with `reportFullyDrawn()`), the last 10 starts and this version's median, frame statistics from FrameMetrics on MainActivity's window (janky %, > 33 ms %, p50/p90/p99; measured for the first 3 minutes after each start, or while its switch is on), Android's own `gfxinfo` numbers, memory (PSS, Java, native, graphics, code; every 5 s while open), the APK and voice model sizes and the ABI, the compile state, and "Copy report". Once per start, a minute after Home is drawn, one line is logged: `logcat -s NovaPerf`.
- **Item 1, the compile.** Detached (`nohup cmd package compile -m speed <pkg> </dev/null >/data/local/tmp/nova-compile.txt 2>&1 &`: all three streams off the ADB connection, or Android 8's shell keeps the command open until the compile ends; no `-f`, per critique A1), so the one ADB connection stays free; done when `dumpsys package dexopt` says `speed`, polled every 30 s for up to 20 min; the time it took is logged (tag Grants, drive log) and shown in the panel. It starts only in Park (or standing still with no gear known), still 30 s after the first frame (critique A4). Then Nova restarts once so the compiled code is used, only when parked, on screen but untouched for 2 min, no dashcam clip being written, no driving overlay, no guidance, no voice panel, no install and none of Nova's own radio or music playing (critique A3); Home blinks back within a few seconds; otherwise the next car start does it. The panel's "Compile now" works only in Park and never alongside the automatic compile.
- **Item 2, x86_64 only.** For the `iccFast` and `iccPublic` build types only, per variant (`androidComponents`, `packaging.jniLibs.excludes`), so `release` (SMARC, AI boxes, phones; also the workflow's minSdk 26 artifact) keeps arm64. `assembleIccFast -PnovaMinSdk=26`: 70.57 MB → 47.01 MB (after `repack.py` + zipalign, as the release script does: 70.55 → 46.99 MB).
- **Item 3, recompose-per-frame.** PingDot, CarStage wheels, Media swirl and equalizer (now `graphicsLayer` scaleY, and no animation clock at all when still), MapArt (pulse read in draw, coast path cached in `drawWithCache`), TouchCar hint, cluster turn signal, voice pulse, Dock bubble and ToastBar (`offset {}`).
- **Item 4 / C2, Backdrop.** The 20 s drift is stepped at ~15 Hz and read in draw; the offscreen layer is used only when the backdrop is still.
- **Item 7, deferred start work** (until the first frame and an idle main thread; at most 15 s after the process starts when Nova's window isn't drawn): GPS (`LiveMap.start`), the OBD adapter connect on start, the 30 s chores timer (updates, compile, remote diagnostics, ABRP), "Hey Nova" (it loads the voice model), and NovaService's CoastPlay USB, reverse bridge, 12 V guard and trip log.

Not done in this build: items 5, 6 and 8, Phase 2 and Phase 3, and the "Measure cold start" button (critique B1: run `am start -S -W` over the relay).

---

## Phase 0: Measure first (1 day, no risk)

**P0.1 Performance panel in Developer tools.** Section 5 has the design. Build it before anything else, so every later change has a before and an after.

**P0.2 Startup markers.**
- In `MainActivity.onCreate` (`ui/MainActivity.kt:67-92`), record `SystemClock.elapsedRealtime()` at entry and at exit.
- Record the first frame with `window.decorView.viewTreeObserver.addOnDrawListener`, posting a remove after the first call.
- Call `reportFullyDrawn()` once Home has its data (`Hub.state` has a first value and the HomeScreen hero is drawn).
- Use `android.os.Process.getStartElapsedRealtime()` (API 24+) as time zero (https://developer.android.com/reference/android/os/Process#getStartElapsedRealtime()).
- Add `Trace.beginSection` / `endSection` around each init call in onCreate. On a bad day you can then run `atrace` / perfetto from the relay.
- **Gain:** none by itself. It is how the 2 s goal gets proved. **Risk:** none.

---

## Phase 1: Quick wins (low risk, about 1 week, ship as iccFast)

Ranked by expected gain per unit of risk.

### 1. Make the after-update AOT compile actually happen and take effect
- **Where:** `icc/Grants.kt:146-157` (`compileOncePerVersion`). It is called 30 s after start by StartupChores (`ui/MainActivity.kt` around line 275).
- **Bugs:**
  - **(a) The 180 s timeout is too short.** `LocalAdb.exec(..., 180_000)` must see "Success" before `compiledVersion` is saved. `-m speed` over about 23 MB of dex on an A3960 can take longer than 180 s **[J]**. If it does, the full compile runs again 30 s after *every* start, and that burns CPU while the car's own software is starting.
  - **(b) The compiled code is never used.** The new oat is picked up only by the *next* process. Nova is HOME and rarely dies, so after an update the owner runs interpreted or JIT code until a reboot or a low-memory kill.
- **Change:**
  1. Run the compile detached and poll it:
     `nohup cmd package compile -m speed -f org.oceanlive.nova > /data/local/tmp/nova-compile.txt 2>&1 &`
     Then every 30 s read the file and `dumpsys package dexopt`. Save `compiledVersion` when the status says `speed`, not when "Success" appears in stdout. Log the duration.
  2. After it succeeds, restart Nova once at a safe moment. Reuse `Grants.restart`, and allow it only when all of these hold: `Driving.parked(...)`, no active guidance, no call, and Nova backgrounded or the screen idle for at least 60 s.
  3. Start the compile no earlier than 2-3 min after boot, not 30 s, so it stays off the car's own boot rush.
- **Gain [J]:** the largest item for the days after each update. Cold start roughly 30-50% faster, and much less jank in the first minutes on each screen, because JIT and interpretation of Compose are slow on Atom.
- **Facts:**
  - Android 8 filters: `quicken` verifies only; `speed-profile` compiles profiled methods ahead of time; `speed` compiles everything ahead of time (https://source.android.com/docs/core/runtime/configure).
  - On API 24-27, side-loaded apps get no profile compile until background dexopt runs (https://developer.android.com/topic/performance/baselineprofiles/overview).
  - `.dm` install needs API 28+ (https://developer.android.com/topic/performance/baselineprofiles/manually-create-measure).
  - On the ICC, then, Nova's own compile is the only reliable way to get ahead-of-time code.
- **Risk:** low. The worst case is today's behaviour.
- **Verify:**
  - `dumpsys package dexopt | grep -A3 org.oceanlive.nova` shows `[status=speed]` and a `[reason=cmdline]` (or similar) newer than the APK install.
  - `cat /data/local/tmp/nova-compile.txt` shows Success.
  - `am start -S -W` TotalTime is lower than the pre-compile run.

### 2. Ship only x86_64 in ICC builds
- **Where:** `build.gradle.kts:38` sets `abiFilters += listOf("x86_64", "arm64-v8a")` for every build.
- **Change:** pick the ABI from the property ICC builds already pass:
  `abiFilters += if ((findProperty("novaMinSdk") as String?)?.toInt() ?: 30 < 30) listOf("x86_64") else listOf("x86_64","arm64-v8a")`
  Do not try this per build type: buildType `ndk.abiFilters` is merged with defaultConfig, not replaced **[J]**.
- **Gain:** about −10 MB of APK and update download. libvosk.so is "~10 MB per ABI (stored uncompressed)" (comment at build.gradle.kts:35-37). Installs get faster, and so does the package scan. It also halves the cost of Ferrostar (2.6 MB/ABI) and MapLibre (11 MB/ABI) when navigation lands.
- **Risk:** low. The ICC is x86_64 (Atom A3960).
- **Verify:**
  - `unzip -l app-iccFast.apk | grep lib/` on the build machine.
  - On the car: `pm path org.oceanlive.nova`, then `ls -la` on that path for the size.
  - `dumpsys package org.oceanlive.nova | grep primaryCpuAbi` = x86_64.

### 3. Stop recomposing every frame: read animation values in draw or layout, not in composition
- **Why:** with Motion on, each of these reads `.value` in composition, so the whole composable recomposes and re-lays out on every vsync.
- **Where, and the fix for each:**
  - `ui/Components.kt:215` PingDot (TopBar, always on screen): read `t` inside `drawBehind`.
  - `ui/CarScreen.kt:143` wheel spin: `graphicsLayer { rotationZ = spin.value }`.
  - `ui/MediaScreen.kt:78` art swirl: `graphicsLayer { rotationZ }`.
  - `ui/MediaScreen.kt:96-98` Equalizer: replace `fillMaxHeight(h)` with `graphicsLayer { scaleY = h; transformOrigin = TransformOrigin(0.5f, 1f) }`.
  - `ui/NavCard.kt:113` MapArt pulse: read inside the Canvas lambda, and build the coast `Path` once in `drawWithCache`. It is rebuilt every frame today.
  - `ui/CarTouch.kt:105` hint, `ui/ClusterScreen.kt:226` blink, `ui/VoiceOverlay.kt:477` pulse: the same pattern.
  - `ui/MainActivity.kt` Dock bubble `offset(x = at)` and ToastBar `offset(y = y)`: use `offset { IntOffset(at.roundToPx(), 0) }`.
- **Template:** copy the loops that already do this right, the fun-look loops at `ui/Components.kt:417-437` and LightBar.
- **Source:** "use the lambda versions of the modifiers whenever possible" (https://developer.android.com/develop/ui/compose/performance/bestpractices).
- **Gain [J]:** the main thread drops from a recomposition plus layout per frame to draw-only work. This is the main fix for "smooth with motion on".
- **Risk:** low.
- **Verify:**
  - With Motion on, run `dumpsys gfxinfo org.oceanlive.nova reset`, sit on Home for 30 s, then run `dumpsys gfxinfo`.
  - Expect "Janky frames" and the 90th percentile to drop, with the 90th percentile under 16 ms as the goal.
  - In the Performance panel, the "recompositions/s" counter on Home should be about 0 with no input.

### 4. Backdrop (Blueprint, Aurora, Ember themes): stop re-recording the full screen every frame
- **Where:** `ui/Components.kt:441` (Backdrop).
- **Problem:** `d` is read in composition, so the whole 1080x1920 offscreen layer is re-recorded every frame. That is about 160 grid lines, each with a `Color.copy`, plus 2 new `radialGradient` brushes.
- **Change:**
  - Split it into a still grid layer (drawn once, cached by `drawWithCache`) and a glow layer moved by `graphicsLayer { translationX/Y }`. Moving a RenderNode property costs no re-record.
  - Create the brushes once in `drawWithCache`.
  - If the split is awkward, at least step the 20 s drift through the existing `slow` path (about 15 Hz). The drift is invisible at that rate **[J]**.
- **Gain [J]:** the largest GPU and CPU cost on those themes. Roughly 4x less work even with the cheap version.
- **Risk:** low.
- **Verify:** on a Blueprint theme with Motion on, compare gfxinfo before and after, and watch the frame graph in the panel.

### 5. Get the HeadUnit poll off the main thread and narrow Hub reads
- **Where:** `icc/HeadUnit.kt:239-258` polls every 500 ms on the main looper. For each value, `event()` calls `javaClass.methods.first{}`, allocating a Method[] each time, and calls `getLatestSensorEvent` twice. That is about 8 reflective binder calls per tick.
- **Change:**
  - Cache the `Method` and `Field` objects once, and call once per value.
  - Run the poll on a dedicated `HandlerThread("headunit")`.
  - Collect narrow slices in `ui/HomeScreen.kt`, TopBar and `ui/AppsScreen.kt`. For example `Hub.state.map { it.linkUp }.distinctUntilChanged()` and `derivedStateOf { Driving.parked(v) }`, instead of the whole state object at the top.
- **Gain [J]:** fewer main-thread stalls (binder calls on the UI thread) at 2 Hz while driving, and far fewer recompositions of Hero, BatteryRing and QuickControls.
- **Risk:** low. Keep state writes thread-safe; `StateFlow` already is.
- **Verify:**
  - Drive, or replay with Demo mode. In gfxinfo, frames over 16 ms should no longer cluster every 500 ms.
  - The panel's main-thread long-task counter should drop.

### 6. Apps, Store and Watch: no PackageManager calls in composition
- **Where:**
  - `ui/AppsScreen.kt:54-76` runs `queryIntentActivities` + `loadLabel` in `remember`, plus `loadIcon().toBitmap()` per tile in composition.
  - `ui/StoreScreen.kt:138` and `ui/WatchScreen.kt:71` call `getInstalledPackages` in composition.
- **Change:** a process-wide `AppCatalog` (labels plus 144 px bitmaps) loaded on `Dispatchers.IO`, warmed after the first frame, and refreshed on `PACKAGE_ADDED` / `PACKAGE_REMOVED`.
- **Gain [J]:** the Apps tab opens in tens of ms instead of hundreds, with no 2 Hz `loadLabel` churn while driving.
- **Risk:** low.
- **Verify:** time the tab switch with the panel's "last screen open" metric, and check gfxinfo for a single long frame on open.

### 7. Cold-start trims in onCreate (each one small, all safe)
- **`LiveMap.start`:** register location updates on a background `HandlerThread` looper instead of the main looper.
- **Navigate card:** show `MapArt` for the first composition. Create the osmdroid `MapView`, and later the MapLibre one, only after the first frame, and only when the card is visible.
- **`TouchCar` (`res/raw/ocean_3d.bin`, 64 KB):** parse on `Dispatchers.Default` behind a `produceState`. Show a placeholder until it is ready.
- **`Grants.ensure`:** the once-per-version process restart (when READ_LOGS is missing) doubles cold start after an update. Run it at the safe moment from item 1, not during launch.
- **Theme:** set `windowBackground` in the launch theme to Nova's background colour (or a layer-list with the logo). There is no SplashScreen API on API 27, but a matching window background removes the "flash" before the first frame.
- **Gain [J]:** about 100-300 ms off the main thread at start, and a better perceived start.
- **Risk:** low.
- **Verify:** `am start -S -W` TotalTime, and the panel's onCreate / first-frame breakdown.

### 8. Bitmaps
- **Background JPEG:** `bb/BbDashboard.kt:1078-1087` decodes the 1080x1920 background at full ARGB_8888 (8.3 MB) on the UI thread. Use `inPreferredConfig = Bitmap.Config.RGB_565` (it is opaque, so half the memory) and decode on IO.
- **Sprites:**
  - `bb/Layout2.kt:172` `spriteCache` holds up to 40 sprites of 390x390 ARGB, about 24 MB, plus tinted copies.
  - Switch to an `LruCache<String, Bitmap>` sized in bytes (about 8 MB), with `sizeOf = bitmap.allocationByteCount`.
  - Pre-decode on a background thread. Today `load()` at Layout2.kt:110 decodes inside `onDraw`.
- **Gain:** about 4 MB plus up to about 16 MB of heap and graphics memory, and no first-draw jank in BatteryBuddy.
- **Risk:** low.
- **Verify:** `dumpsys meminfo org.oceanlive.nova`. Graphics and Java Heap should fall after opening the Battery tab.

---

## Phase 2: Bigger levers (medium risk, 2-3 weeks, one week on the owner's car before iccPublic)

### 9. R8 for iccFast and iccPublic (shrink and optimise, no obfuscation)
- **Where:** `build.gradle.kts:59` and `:71` both have `isMinifyEnabled = false`. The comment at :70 records the owner's deliberate choice to avoid risk.
- **Change:**
  - Turn on `isMinifyEnabled = true` with `proguard-android-optimize.txt` and `-dontobfuscate`, so stack traces stay readable and reflection by name keeps working.
  - Add `isShrinkResources = true` only once the resource keeps are in place.
- **Keep rules:**
  - `-keep class com.sun.jna.** { *; }`, `-keep class org.vosk.** { *; }` (and later `uniffi.**` / `com.stadiamaps.ferrostar.**` for Ferrostar).
  - The `@JavascriptInterface` bridge in `bb/Layout2.kt` Car3dView.
  - `org.osmdroid.**` (it uses some reflection) and later `org.maplibre.**` (its consumer rules ship in the AAR).
  - Everything reached by `Class.forName` or reflection: the android.car probes in `icc/HeadUnit.kt`, `CarSource.init`'s `Class.forName("android.car.Car")`, and the `:stubs` UpdateEngine classes. Those are compileOnly platform classes, so add `-dontwarn android.os.UpdateEngine**`.
  - `res/raw/keep.xml` with `tools:keep="@drawable/bb_bg_*,@drawable/bb_mg_*"`, because bb uses `getIdentifier`.
  - Before enabling, grep for `Class.forName`, `getIdentifier`, `::class.java.getMethod` and `javaClass.methods` to find any others.
- **Gain [J]:**
  - Dex drops from about 23 MB to about 5-9 MB. Fewer classes to load and verify at start means 20-40% faster cold start.
  - The `speed` compile in item 1 runs 2-4x faster and its oat is smaller. Fewer code pages in RAM (the "Code" line in meminfo).
  - About 4-6 MB smaller APK.
  - Google lists R8 first for Compose performance (https://developer.android.com/develop/ui/compose/performance).
- **Risk:** medium. The failure is a missing-class crash on a code path nobody tested.
- **Mitigation:**
  - Build `iccFast` with R8 and walk a test list: every tab, voice command, OTA install, dashcam, BatteryBuddy 3D, cluster, and Reverse handover.
  - Keep `mapping.txt` for each build in R2.
- **Verify:**
  - `unzip -l` shows the dex sizes.
  - On the car: `dumpsys package dexopt` compile time (from the item 1 log) and `am start -S -W`.
  - `dumpsys meminfo` Code and TOTAL PSS.

### 10. Baseline profile plus profileinstaller (pairs with item 1)
- **What:**
  - Add `androidx.profileinstaller:profileinstaller` explicitly (it is already transitive through Compose).
  - Generate an app baseline profile with the Baseline Profile Gradle plugin on an x86_64 API 33+ emulator: startup, opening each tab, Motion on.
  - R8 rewrites the profile to match the shrunk code.
- **Use on the ICC:**
  - profileinstaller writes the reference profile on API 24-27.
  - Compile with `cmd package compile -m speed-profile -f org.oceanlive.nova`, not `speed`, but only if `speed` still runs too long after R8. `speed-profile` builds a smaller oat and finishes faster, but anything not in the profile stays JIT.
  - With R8 in place, keep `speed` and use the profile only as the fallback **[J]**.
- **Gain:** a faster and more reliable compile, and less oat in RAM (with speed-profile).
- **Risk:** low to medium, because it adds build tooling.
- **Verify:** `dumpsys package dexopt | grep -A3 org.oceanlive.nova` shows `speed-profile`, and the profile is listed as non-empty.

### 11. BatteryBuddy: keep one host alive; slim the 3D model
- **Where:** `ui/BatteryScreen.kt:113` builds a new `BbHostView` each time the tab is shown and destroys it when it leaves. That is the 8.7k-line view tree plus the Car3dView WebView (`bb/Layout2.kt:1553`), which loads three.js (650 KB) and `ocean-lite.glb` (4.1 MB).
- **Change:**
  - Keep a single `BbHostView` held by an app-scoped holder while Nova is in the foreground, and reattach it on tab show.
  - Free it in `onTrimMemory(TRIM_MEMORY_UI_HIDDEN / RUNNING_LOW)`. Today only `voice/VoiceEngine.kt:95` overrides onTrimMemory. Add one central `MemoryPolicy` that frees the BbHostView, the sprite LRU, the Apps icon cache and the map tile memory cache.
  - Compress the glb with `gltfpack -cc` (meshopt) or Draco, and quantise or resize its textures. Under 1 MB looks plausible **[J]**.
- **Gain:**
  - The tab switch to Battery goes from seconds to instant.
  - The glb parse in the WebView renderer gets about 3x faster, and its memory drops.
  - There is a trade-off: about 20-40 MB stays resident while in the foreground **[J]**. The trim callback handles the low-memory case.
- **Risk:** medium. The view lifecycle must handle Compose's `AndroidView` reattach.
- **Verify:**
  - Time the tab open in the panel.
  - `dumpsys meminfo org.oceanlive.nova`, plus the sandboxed WebView process in `dumpsys meminfo | grep sandboxed`.

### 12. Background JPEGs to WebP
- **Where:** `res/drawable-nodpi/bb_bg_*.jpg`, about 5 MB, progressive JPEG.
- **Change:** convert to lossy WebP at about q80. API 27 decodes it.
- **Gain [J]:** about 2-2.5 MB off the APK. Decode time is about the same.
- **Risk:** low.
- **Verify:** the APK size, and compare the backgrounds by eye.

---

## Phase 3: Keep it fast as navigation lands (guardrails for the nav work)

These protect the 2 s start and the memory budget from the new map and guidance stack.

### 13. Defer the map engine, and keep only one map
- MapLibre, the recommended successor to osmdroid, must not load at cold start.
  - Call `MapLibre.getInstance()` and `System.loadLibrary` lazily, when the Navigate card or screen first becomes visible after the first frame.
  - Keep exactly one MapView, owned outside Compose. NovaApp is composed twice (MainActivity plus the `icc/DriveOverlay.kt` overlay), and each MapView doubles the GL and tile memory.
  - Use SurfaceView mode, not TextureView, and `setMaximumFps(30)`.
  - Use a lean style: no hillshade, no 3D, no POI icons below z15.
  - Set the prefetch delta to 0-2.
  - Pause in onStop.
  - Native libraries stay uncompressed so the 11 MB `.so` is mapped from the APK (AGP default for minSdk ≥ 23; verify with `unzip -v app.apk | grep libmaplibre`, which should show method "Stored").
- **Kotlin and R8:** MapLibre 13.8 pulls in kotlin-stdlib 2.2.10, so a Kotlin bump (2.0.21 → 2.1/2.2) comes with it. Do that bump and the R8 change (item 9) in separate releases, so a regression can be traced to one of them **[J]**.
- **Verify:**
  - Cold start TotalTime is unchanged with nav installed.
  - `dumpsys meminfo` Graphics plus Native with the map open stays within the budget (proposed: map adds ≤ 60 MB PSS **[J]**).
  - gfxinfo while following GPS.

### 14. Load Ferrostar or the guidance engine only when guidance starts
- Load `libferrostar.so` and JNA on the first route, not at start.
- Run the 1 Hz state machine off the main thread.
- Drop the engine about 5 min after arrival.

### 15. Budget check in CI [J]
- Fail the ICC build if the APK grows by more than 2 MB without a note in the PR.
- Print the dex size and the native libraries per ABI in the build log.

---

## Expected outcome [J]

| Metric | Today (est.) | After Phase 1 | After Phase 2 |
|---|---|---|---|
| Cold start, compiled (`am start -W` TotalTime) | 2.5-4 s | ~2 s | 1.2-1.8 s |
| Cold start, first hours after an update | worse (JIT) | ≈ compiled, after the safe restart | same |
| Janky frames, Home, Motion on | high (recompose every vsync) | < 10% | < 5% |
| PSS, Home idle | measure | −10-20 MB | −30-50 MB (R8 code pages, bitmaps, trim policy) |
| APK (ICC) | 41.8 MB | ~31 MB | ~22-25 MB |

All of these must be replaced with car numbers from the Performance panel (Phase 0) before and after each phase.

---

## 5. In-app "Performance" panel (Developer tools)

**Where:**
- Add a `PerformancePanel()` group to the Developer tools page in `ui/SettingsScreen.kt:72-79`, next to `AdbSettings()` and `CarProbeSettings()`.
- The data lives in a new app-scoped `org.oceanlive.nova.perf.Perf` object, so it survives the double composition and the overlay's `hide()`.
- It is built only while the page is open, like the rest of Developer tools.

**What it shows (all on-device, no PC needed):**

1. **Startup** (from P0.2, kept for the last 10 starts in SharedPreferences `perf`):
   - Process start → `Application`/provider → `onCreate` entry → `onCreate` exit → first frame → fully drawn, in ms.
   - Each start is tagged with the versionCode and the compile status.
   - A "Measure cold start" button runs `am start -S -W -n org.oceanlive.nova/.ui.MainActivity` through `LocalAdb.exec`. It shows a confirm dialog first ("Nova will restart"), is allowed only when parked, and parses TotalTime/WaitTime into the history after the relaunch.
2. **Compile state:**
   - The output of `LocalAdb.exec("dumpsys package dexopt")`, filtered to `org.oceanlive.nova` (status and reason).
   - The last compile duration and result, from item 1's log.
   - A "Compile now (speed)" button, which runs the detached compile.
3. **Frames, live:**
   - On API 24+, a `Window.addOnFrameMetricsAvailableListener` on MainActivity's window and on the overlay window when there is one (https://developer.android.com/reference/android/view/FrameMetrics).
   - Or `androidx.metrics:metrics-performance` (JankStats), which wraps the same thing (https://developer.android.com/topic/performance/jankstats).
   - Show: fps over the last 5 s; the share of frames over 16.7 ms and over 33 ms; p50/p90/p99 frame time; and the current screen name, so you see "Home + Motion: 4% janky".
   - A "Reset + read gfxinfo" button runs `dumpsys gfxinfo org.oceanlive.nova reset`, waits 30 s, then shows the summary lines (Janky frames and the percentiles). This gives a system-measured number that matches what a PC would show.
   - A Motion toggle sits right here (`Motion.set`, `ui/MainActivity.kt:281`) for quick on/off comparisons.
4. **Recompositions** (debug aid, off by default): a counter modifier on the main screens (a SideEffect increment), shown as recompositions/s. It should be about 0 on an idle Home.
5. **Main-thread long tasks:** a `Looper.getMainLooper().setMessageLogging` printer, enabled only while the panel is open, that counts messages over 50 ms and shows the last 5 with their target class (`Handler`/callback). This catches binder calls on the UI thread, such as HeadUnit.
6. **Memory:**
   - `Debug.getMemoryInfo(mi)` → `mi.getMemoryStat("summary.total-pss")`, `summary.java-heap`, `summary.native-heap`, `summary.graphics` and `summary.code`, refreshed every 5 s. `getMemoryStat` is API 23+, and reading your own process is not rate-limited on API 27.
   - `ActivityManager.MemoryInfo`: system `availMem` and `lowMemory`.
   - The last `onTrimMemory` level and when it arrived.
   - A "Full meminfo" button runs `dumpsys meminfo org.oceanlive.nova` and also shows the WebView sandboxed process line.
7. **APK and libraries:** the APK size (`File(applicationInfo.sourceDir).length()`), the ABI, and `extractNativeLibs` (`applicationInfo.flags and FLAG_EXTRACT_NATIVE_LIBS`).
8. **Export:** "Copy report" puts a plain-text snapshot of all the above on the clipboard. "Upload" reuses the existing diagnostics upload path in Developer tools, so before and after reports from builds can be compared.

**Cost of the panel:** nothing when closed. The listeners and the main-looper printer are registered only while it is composed. Startup markers are a few `elapsedRealtime()` calls.

---

## Order of work (summary)

1. **P0:** the Performance panel and startup markers. Record the baselines.
2. **P1:**
   - Fix the compile (detached run, status poll, safe restart).
   - x86_64-only ICC builds.
   - Lambda modifiers everywhere.
   - Backdrop split.
   - HeadUnit thread and narrow Hub reads.
   - AppCatalog.
   - onCreate trims and windowBackground.
   - Bitmaps (RGB_565, sprite LruCache).
3. **P2:**
   - R8 with no obfuscation, on iccFast for 1 week, then iccPublic.
   - Baseline profile.
   - BatteryBuddy host retention, glb compression and central `onTrimMemory` policy.
   - WebP backgrounds.
4. **P3 (with navigation):**
   - Lazy MapLibre, one MapView, SurfaceView at 30 fps with a lean style.
   - Lazy Ferrostar.
   - Kotlin bump separate from R8.
   - APK and memory budgets in CI.

Repo files referenced: `android/app/build.gradle.kts`, `.../src/main/java/org/oceanlive/nova/icc/Grants.kt`, `.../icc/LocalAdb.kt`, `.../icc/HeadUnit.kt`, `.../icc/DriveOverlay.kt`, `.../ui/MainActivity.kt`, `.../ui/SettingsScreen.kt`, `.../ui/AdbScreen.kt`, `.../ui/Components.kt`, `.../ui/HomeScreen.kt`, `.../ui/AppsScreen.kt`, `.../ui/BatteryScreen.kt`, `.../ui/NavCard.kt`, `.../bb/Layout2.kt`, `.../bb/BbDashboard.kt`, `.../nav/LiveMap.kt`. The `route/` package now exists (`route/RoutePlannerApi.kt`, `EnergyModel.kt`, `ChargeCurve.kt`). The navigation guardrails in Phase 3 assume map and guidance sit on top of that package and load lazily.

---

# Critique (to apply in the build)

ADVERSARIAL REVIEW: Nova speed plan, checked against android/app (read-only; no edits, no scratch files)

Paths are relative to android/app/src/main/java/org/oceanlive/nova/ unless stated. [J] = my judgement. Repo facts were checked in the code or in the built APK at android/app/build/outputs/apk/iccFast/app-iccFast.apk.

== A. Claims that are wrong or overstated ==

A1. Item 1(a), "the full compile runs again after every start": mostly wrong.
- The current command is `cmd package compile -m speed <pkg>` with no `-f` (icc/Grants.kt:146-157). Once the oat is already at `speed`, ART reports that no dexopt is needed, so a rerun is a quick no-op that prints Success.
- On a timeout, LocalAdb.exec (icc/LocalAdb.kt:94-104) catches the SocketTimeoutException as an IOException, closes the socket and retries once. When the socket closes, only the `cmd` client dies. The dexopt keeps running inside system_server/installd [J]. The retry then normally ends in a fast Success, and `compiledVersion` gets saved.
- The real bug the plan misses: `exec` is `@Synchronized`. The compile holds the single LocalAdb lock for up to 2 x 180 s (`soTimeout` is an idle-read timeout, and `cmd compile` prints nothing until it ends). For that whole time every other LocalAdb user is blocked: the ADB tools box, AppUpdates installs, RemoteDiag, ensureMic and freeMemory.
- Correction: running the compile detached is right, but the reason is to free the lock. Do not add `-f`: it forces a full recompile every time it is retried. Use the pattern that already exists in the repo (the "Speed up all apps" button from commit 0c9cd33 runs `... > /data/local/tmp/nova-compile.log 2>&1 &`).

A2. "The compile takes more than 180 s" contradicts the repo. Grants.kt's KDoc says "takes about half a minute". Neither number has been measured. Make it a Phase 0 measurement (log the duration) and do not design around either number.

A3. Item 1(b), "Nova is HOME and rarely dies, so it needs a forced restart": doubtful.
- `Grants.freeMemoryOnStart` detects a "car start" from the boot time (`currentTimeMillis - elapsedRealtime`). That only works if the ICC reboots, or the process restarts, at each car start.
- An app update installed by AppUpdates also kills and restarts Nova.
- Check with `cat /proc/uptime` at car start before building any restart logic.
- If a restart is still wanted:
  - `Grants.restart` is `private` (Grants.kt:57).
  - It kills the whole process. The manifest has no `android:process` entries, so that includes NovaService, DashcamService (a recording in progress), OBD, ClimateOverlay and the BackButtonService accessibility service, which owns the driving overlay.
  - Add these gates: the dashcam is not recording, and the DriveOverlay is not showing.

A4. Item 1.3 (start the compile 2-3 min after boot) and Item 7 (spread out the chores) go against a decision the owner wrote down. ui/MainActivity.kt:266 says "Everything together 30 s after launch (the owner's choice: all there soon, rather than spread out)". Raise it with the owner as a trade-off; do not just change it.

A5. Item 7, Theme: already done. Theme.Nova (res/values/themes.xml) already sets `windowBackground` to #FF000000, and `Themes.paint(window)` runs before setContent. The most this can add is a per-look colour. Remove it as a "win".

A6. Item 2's Kotlin expression compiles (Elvis binds tighter than `<`), but it duplicates logic. Reuse the existing pattern instead: `abiFilters += if (minSdk!! < 30) listOf("x86_64") else listOf("x86_64","arm64-v8a")`, the same form as the `update_app_target` resValue line. The saving is confirmed from the APK: lib/arm64-v8a holds about 10.23 MB stored, so the APK goes from 41.8 MB to about 31.6 MB.

A7. Item 9 (R8): "-dontobfuscate, so reflection by name keeps working" is misleading.
- Shrinking and optimisation (inlining, class merging, removing unused members) still break reflection.
- AGP is 8.7.2 (android/build.gradle.kts), so R8 runs in full mode by default. That is more aggressive, for example with constructors of classes created by reflection. Keep rules are still needed for every reflective path.
- The repo has 18 hits for getIdentifier / Class.forName / JavascriptInterface, plus HeadUnit's `javaClass.methods`.
- A bigger reason for R8 that the plan misses: without it, Compose keeps its sourceInformation/trace calls, which R8's shipped rules strip. Google says Compose performance should only be judged in release builds with R8 (https://developer.android.com/develop/ui/compose/performance).
- The "20-40% faster cold start from fewer classes" is weak once the app is fully AOT-compiled [J]. The solid gains are compile time, oat size and RAM for code.

A8. Item 10: profileinstaller and a profile are already in the APK (assets/dexopt/baseline.prof, 7 KB, from the libraries). So `speed-profile` can be tried today without new tooling. An app-specific profile is the only new part.

A9. Item 12: the JPEGs are stored uncompressed in the APK (res/*.jpg "Stored"). The 15 bb_bg_*.jpg files total 5.2 MB, all 1080x1920 progressive. WebP saves APK bytes; "decode time about the same" is unverified [J].

A10. Item 8: RGB_565 is right for memory, but dark photo gradients will band [J]. Set `inDither`, or check visually, before shipping. The sprite numbers are confirmed: bb_car3d_* are 390x390 RGBA in drawable/, decoded with inScaled=false (608 KB each, cap of 40 means about 24 MB), and spriteCache is cleared at more than 40 entries (bb/Layout2.kt:172-178).

== B. Risky changes ==

B1. Verify section, `am start -S -W` from Nova's own ADB tools box (ui/AdbScreen.kt) or from the Performance panel: `-S` force-stops Nova itself. That kills the LocalAdb connection and the UI waiting for the output, so the result is lost. Run it over the ICC relay only, or detached: `nohup sh -c 'sleep 2; am start -S -W -n org.oceanlive.nova/.ui.MainActivity > /data/local/tmp/nova-start.txt' &`, then read the file after Nova comes back. The same applies to the Performance panel's "cold start" button.

B2. Item 11, one shared BbHostView: BatteryDashboard is composed in two windows, because NovaApp() runs in MainActivity (ui/MainActivity.kt:90) and in the DriveOverlay ComposeView (icc/DriveOverlay.kt:140). A single View cannot have two parents. The holder must detach it from one window before attaching it to the other.
- Freeing it on TRIM_MEMORY_UI_HIDDEN may fire while the accessibility overlay is the visible UI [J].
- Also note that ocean.glb (5.2 MB, used only in `?viewer=1` mode, assets/bb_car3d/index.html:241) ships alongside ocean-lite.glb (4.1 MB). Compress both, or load the viewer model lazily. The plan only mentions the lite model.

B3. Item 1, compiling the full 23 MB of dex (classes.dex 13.6 MB + classes2.dex 9.4 MB) with `-m speed` produces a large oat on /data and more code pages in RAM. That works against the memory goal [J]. Measure the oat size (`ls -la /data/app/org.oceanlive.nova-*/oat/x86_64/`) and compare it with `speed-profile` after R8.

B4. Item 7, moving `Grants.ensure` later: READ_LOGS feeds HeadUnit's `fromLog` signals, so those signals would be missing until the deferred restart happens. Spell out that trade-off.

B5. Item 5 assumes the android.car HeadUnit path is active on the Ocean ICC. Confirm with logcat or the Performance panel that `sensors != null` there before ranking this item high. The code claims (8 reflective calls per tick, on the main looper, icc/HeadUnit.kt:239-265) are confirmed.

== C. Big wins the plan missed ==

C1. The driving overlay is a new cold composition on every Park-to-Drive change. `DriveOverlay.show` builds a new ComposeView with a full NovaApp() each time, and `hide` destroys it (DriveOverlay.kt:120-169). That is the start the driver feels most often. Add a "lock seen to overlay first frame" metric in Phase 0. Consider keeping the overlay view alive and toggling its visibility, or pre-warming it while in Park [J].

C2. Backdrop (ui/Components.kt:439-447): when it drifts, the `CompositingStrategy.Offscreen` layer makes things worse. Every frame renders into an offscreen buffer and is then composited, a full 1080x1920 twice. Use Offscreen only when the backdrop is still. Backdrop also runs on the cluster display (ClusterScreen.kt:163), so the cost is paid twice when the cluster is present. The 15 Hz `slow` stepping already exists for the fun looks (Components.kt:418-433); reuse it for BLUEPRINT/AURORA/EMBER as the cheap fix.

C3. Already done well, so drop it from the plan: VoiceEngine loads the Vosk model lazily and frees it on TRIM_MEMORY_RUNNING_LOW (voice/VoiceEngine.kt:49, 91-100). Extend that same callback into the proposed MemoryPolicy instead of adding a second one.

C4. Item 3 is confirmed for CarStage (ui/CarScreen.kt:143), MediaScreen art swirl (:78), MapArt (NavCard.kt:113) and PingDot (Components.kt:215). The CarStage one is worse than the plan says: the whole stage, including the tyres, recomposes every frame.

== D. Smaller corrections ==
- "Ship as iccFast" is fine: iccFast is already `isDebuggable = false` and signed with the debug key (build.gradle.kts:63-71).
- Phase 3: the project is on Kotlin 2.0.21. A MapLibre build that pulls in kotlin-stdlib 2.2.x means upgrading the Kotlin and Compose compiler plugins too. Budget for it.
- LiveMap already requests location from a worker thread, with callbacks every 2 s on the main looper (nav/LiveMap.kt:43-49). The gain from moving it is negligible; drop it or rank it last.
- The ocean_3d.bin parse is already cached in a static (ui/Ocean3D.kt:27). Only the first parse would move off the main thread.

No web fetches were made in this pass. The one external fact used (Compose performance should be judged in R8 release builds) is the plan's own cited URL, https://developer.android.com/develop/ui/compose/performance. The other platform-behaviour statements are marked [J].
