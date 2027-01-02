# Nova on the Ocean's ICC: everything so far

Status as of 7 December 2026, Nova **0.1.1 (build 4)**. This covers the ICC side only: what the Ocean's
infotainment computer is, how Nova runs on it, every feature built for it, what was tried and ruled out, the
tools and server pieces behind it, and what is still open. SuperNova, Light and the boards have their own docs
([nova-design.md](nova-design.md), [light-research.md](light-research.md)).

Contents: [1 The ICC](#1-the-icc) · [2 Getting Nova on](#2-getting-nova-on-the-icc) ·
[3 ADB from inside Nova](#3-adb-from-inside-nova) · [4 Features](#4-what-nova-does-on-the-icc) ·
[5 Ruled out](#5-tried-and-ruled-out) · [6 Server](#6-server-hardwareoceanliveorg) ·
[7 Tools](#7-tools-and-captures) · [8 Rules](#8-rules-we-keep) · [9 Open](#9-open-items) ·
[10 Files](#10-where-things-are)

---

## 1. The ICC

Everything here was read on the owner's car by Nova's own checks (Settings, Developer, each check uploads a
report to the server).

### Hardware and system

| | Value |
|---|---|
| Unit | Harman "titan_fisker_ed" |
| Processor | Intel Atom A3960 (Apollo Lake), 4 cores, 1.9 GHz, x86_64. No ARM translation |
| Memory | 4.5 GB |
| Android | 8.1 (API 27), security patch 2021-10-05, build `FISKER_MY23_R9.4.6`, built 3 Dec 2025 |
| How it runs | As a virtual machine guest on QNX (virtio disk `vda`, kernel 4.9.232) |
| Boot | A/B slots (running B), bootloader shown **unlocked** (orange), vbmeta unlocked, `ro.debuggable=0` |
| Treble | On; vendor is 8.1; HALs: vehicle 2.0, audio 2.0, graphics composer 2.1, camera 2.4, EVS 1.0, plus Harman's own (SOME/IP telltale, warning, menu, navigation) |
| Partitions | System 5 GB per slot, vendor 1.2 GB per slot, data 17 GB |
| SELinux | Enforcing |

The car in question runs **OV Loop OS 2.6** (a paid third-party ICC software). The unlocked boot, AutoKit and
probably the open ADB port come from that, not from Fisker's own software.

### Screens

| Android display | Size | What it is |
|---|---|---|
| 0 | 1080 x 1920 | The main (centre) screen. Apps get 1080 x 1804; the rest is the system's |
| 1 | 1280 x 400 reported | The **climate strip** under the screen. Only the **top ~66 px** is visible and takes touch. Fisker's `ButtonBarActivity` draws it |
| 2 | 1280 x 400 | An output that appears nowhere |

The **driver display** is drawn by QNX itself; Android has no screen there (see 5.1).

### Input devices

| Device | What |
|---|---|
| `/dev/input/event2` "himax-touchscreen" | Main screen touch |
| `/dev/input/event1` "Atmel maXTouch" | Climate strip touch (raw X 0–1280, Y 0–67), mapped to display 1 |
| `/dev/input/event0` | Power button |

The physical buttons under the strip (temperature, fan, home, volume, passenger temperature) are **not**
Android input devices: they go to the car directly.

### Network

- Wi-Fi `wlan0`, Ethernet `eth0` 192.168.100.3, TBox `tbox0` (a USB MediaTek modem, 0E8D:2028).
- Firewall: **incoming connections refused**; outgoing only to ports **80 and 443**.

### Car data Android can read

The Car API (`android.car`, reached by reflection) gives Nova, through `CarSensorManager`:

| Sensor | Meaning |
|---|---|
| 2 | Speed (m/s) |
| 4 | Odometer (km) |
| 7 | Gear: 100 Drive, 101 Park, 102 Reverse, 0 Neutral (the car service converts the HAL's GEAR_SELECTION; a HAL value it can't convert is dropped and the last gear stays, so Park often reads 0 or the old gear: see 4.2) |
| 9 | Night mode |
| 11 | Driving status |
| 22 | Ignition |

HVAC, cabin, vendor extension, power, diagnostics and cluster managers need **signature** permissions: blocked.

Fisker's own services write battery values to the system log, which Nova reads (4.2):

- `I/FSR: FiskerVehicleElectricEngineService ... derived batteryCharge: X [kWh] levelPercentage: N [%]`
- `D/FiskerVehicleVHALServiceBase: event=onBatteryChargeRatePluggedChanged(-1.9)` (kW)
- `event=onDcDCInputVoltageChanged(372.1)` (HV volts)
- `batterRangeMetersOut: updated:` and TomTom's `RemainingRange:N` (metres)
- 12 V: `getprop sys.external.amplifier.volt`

Climate values (temperature, fan) are **not** in the log, and the vehicle HAL dump is refused to ADB.

### The driving lock

Android's car service blocks every activity that isn't on Fisker's allow-list once the car leaves Park, and Fisker
puts its "safety lock" (or its own home) in front. The list: Android system apps, Android Settings, Fisker's app
(TomTom), Fisker's engineering menu, and AutoKit. Nova isn't on it and can't be added (needs a signature
permission). Nova works around it with an overlay (4.5).

---

## 2. Getting Nova on the ICC

- **Route used:** AutoKit (`cn.manstep.phonemirrorBox`, installed by OV Loop OS 2.6, holds the install permission)
  led to Android's own launcher and installer. The exact method came from a private contact and is **not
  written down in the repo**.
- **Since then:** Nova updates itself over the air (4.1), so AutoKit isn't needed again on this car.
- **Cars on Fisker's own 2.2 software** have no AutoKit and no open door. Routes considered (section 9): SuperNova
  over HSD (no ICC software change at all) is the clean one.

---

## 3. ADB from inside Nova

The key discovery: **adbd listens on 127.0.0.1:9250, answers CNXN with no key**, and runs commands as Android's
`shell` user (groups include `input`, `log`, `adb`, `sdcard_rw`, `net_bt_admin`, `readproc`).

- `icc/LocalAdb.kt` speaks the ADB protocol to it directly. adbd stops listening after a connection closes, so Nova
  **keeps one connection open** and reuses it (`exec(command, timeoutMs, limit, waitMs)`).
- Nova never installs apps silently: its own updates, CoastPlay's first install, updates for a CoastPlay too old to
  update itself, and apps from the Store, a link or a file open Android's install screen in Park and the owner taps
  Install. A newer CoastPlay installs its own updates (`icc/CoastPlayUpdateAsk.kt`, `icc/CoastPlayUpdateNow.kt`).
- Bridges for a computer: a Wi-Fi bridge on 5556 (useless: the firewall refuses incoming) and a **reverse
  bridge** where Nova connects out to a computer on port 80 or 443 running `tools/icc-adb/icc-adb-relay.py`. The
  computers share one kept adbd connection (`icc/AdbdKeeper.kt`), so one that leaves doesn't restart the car's adbd.
- **What shell can do for Nova:** grant permissions (`READ_LOGS`, `DUMP`, `WRITE_SECURE_SETTINGS`,
  `PACKAGE_USAGE_STATS`, location, notification listener, `SYSTEM_ALERT_WINDOW` through appops), read the whole log,
  dump services, install apps, kill background apps, compile apps, set the home activity, and **write touches to
  `/dev/input/event1`** (group `input`).
- **Restarting the screen:** plain `reboot` as `shell` restarts it, no root needed (seen to work on one car: adbd answered
  again about 50 s later). The connection drops without an answer, which is how it looks when it worked. Quick settings,
  "Restart screen" (`icc/ScreenPower.kt`): in Park only, with a second tap. `reboot -p` is untested, so "Power off screen"
  isn't shown.
- **What shell can't do:** signature permissions (car HVAC, Alexa car control), `lshal debug` on the vehicle HAL,
  `/proc/cmdline`, writing system partitions.

`icc/Grants.kt` re-grants the permissions after each update (an update drops them) and restarts Nova once.

---

## 4. What Nova does on the ICC

Builds are the `iccFast` type (optimised, not debuggable, signed with the debug key so they install over the
earlier builds), with `-PnovaMinSdk=26`. Version scheme: a **version name per major update**, a **build number
that restarts at 1** for each; Android's `versionCode` is made from both (0.1.1 build 4 = 101004) so it always grows.

### 4.1 Over-the-air updates

- Release target **`app-icc`** on hardware.oceanlive.org. `icc/AppUpdates.kt` checks, downloads and installs
  through Android's install screen, only in Park (the owner taps Install; the card says "Waiting for Park", then
  "Tap Install"). The quiet install through the car's ADB and the "Update while driving" setting were removed
  (they kept failing). Settings, Updates: **Check for updates now**.
- Published so far: 0.1.0 builds 11–50, then 0.1.1 builds 1–4.
- For a car without internet, a phone can fetch the build and hand it over (CoastPilot and CoastPlay, `icc/UpdateBridge.kt`).
  While `app-icc` is locked, that works only for the cars on the server's `PHONE_DOWNLOAD_DEVICE_IDS`, empty by default: the phone
  then sends this car's device hash, never the owner key. `hardware/README.md` says what to weigh first.

### 4.2 Car data (`icc/HeadUnit.kt`, source "Head unit")

- Sensors polled every 500 ms: speed, gear (100/101/102 mapping, D and R were swapped once and fixed), odometer,
  ignition, driving state.
- **Gear, Park:** the car's own gear signal from the log comes first: the vehicle service logs each change
  (`event=onGearSignalChanged(gear_P)`; values gear_P, gear_N, R_gear, D_gear, gear_E, gear_S), and its system UI logs
  it before an update (`vhal gear position: gear_P`). Nova reads the newest such line once at start, then each new one,
  and trusts it only while the log reader is still reading (30 s). Without it, sensor 7 is the fallback (in Park it
  often reads 0 or the gear before). A P at more than 5 km/h counts as unknown. The log line
  `HeadUnit: gear raw=... current_gear raw=... log gear=...` shows both sources side by side.
- Fisker's log read through ADB: **only the new lines since the last read (`logcat -T <time>`), every 10 s**
  (it was 4000 lines every 3 s, which slowed the unit). Gives battery %, kWh, charge power, HV volts, range.
- **Range:** Fisker's own range always wins. Each time it reports, Nova learns the car's current km per kWh
  (cold, heating and driving included) and keeps it; until the next report it estimates with that (marked ≈).
  The old fixed 210 Wh/km estimate showed ~100 mi on a 27 °F day when the car said ~34 mi.
- 12 V from the amplifier property.

### 4.3 Apps: library and store

- **App library** (`icc/AppLibrary.kt`): apps chosen for the car on the server, per approved library ID. APK
  entries, or link entries pointing at the maker's download (Firefox, Firefox Focus).
- **Install an app**: from a link or a picked file, with Android's install screen in Park (`icc/AppInstaller.kt`).
- **Store tab** (`icc/Store.kt`, `ui/StoreScreen.kt`): your library, plus **4,180 F-Droid apps** that run on the
  ICC (API ≤ 27 and x86/x86_64 or no native code), from a ~0.7 MB catalog the server builds; downloaded once a
  day and searched locally. Updates view for installed apps.
- Notes: ABRP 5.5.x (universal, x86_64) installs but showed a white screen then crashed (crash report button
  added, cause not yet read); Apple Music current needs a newer Android; Firefox runs but is heavy (Focus is lighter).

### 4.4 Media and Bluetooth

- **Media source switch** (Media screen): **Apps** (any app's media session) or **Bluetooth**.
- **Bluetooth** (`media/BluetoothAudio.kt`): connects to Android's Bluetooth media browser (found by asking
  Android, not by name), falling back to the Bluetooth media session; play/pause/skip go to the phone over AVRCP.
  **Works on the car**, through the speakers.
- **AutoKit's session always claims to be playing** with no title; Nova never lets such a session win over a real
  one (`Media.best`).
- **Album art:** the ICC's Android can't receive cover art over Bluetooth, so Nova looks the song up in Apple's
  iTunes search (artist and title only) and uses a result only if artist, song (and album when sent) match;
  otherwise no picture rather than a wrong one. Keeps the last 30 covers.
- **Phones panel** (`media/BtDevices.kt`): paired phones, Connect (audio and calls), Disconnect, Forget. Pairing a
  new phone needs the car's own confirmation, so **Pair a new phone opens the car's Bluetooth screen**.
- Opening Fisker's app (long press) used to stop Bluetooth audio; Nova now restarts it after Fisker opens (build 4).

### 4.5 Nova as the launcher, in Drive too

- **Floating Back and Home buttons** (`icc/BackButtonService.kt`, an accessibility service): Back, Home (opens
  Nova); long press on either opens **Fisker's app**, and Nova then stays out of the way until opened again.
  With CoastPlay installed there is a third, which wears the icon of the app a tap opens (`icc/SwapIcon.kt`), read from
  that app's launcher entry: the whole icon with nothing around it, as large as the others' circle; Driftwood's is its round
  mark without the light ground, any other with a ground of its own is cut to the look's shape. The other buttons are clear
  inside: a thin line and a sign, white in a dark look and dark in a light one, each with a thin rim of the opposite so
  they are read on black and on white. All of them fade a little 6 s after the last touch.
- **A word beside each button** (`icc/ButtonHints.kt`): once, with Driftwood in front in Park (P read, no call, camera,
  driving lock or question of Android's), and again from Help, "The floating buttons". Any touch ends it; one on a
  button does that button's job too. "Seen" (`hintsSeen` in `back_button`) is kept after a second on the screen; one
  that ended earlier comes at the next Park.
- **Make Nova the home screen** / back to Fisker's (`cmd package set-home-activity`).
- **Nova in Drive** (`icc/DriveOverlay.kt`): when the driving lock covers Nova, or Fisker's home comes up by itself
  (leaving Park, or at start), Nova comes back as a full-screen overlay of its accessibility service, which the lock
  doesn't cover. Back in Park the real Nova returns. Video apps, games, photo viewers and browsers still open only in Park (Nova's own rule,
  `car/Driving.kt`); other apps open at any speed, and the car's lock still applies to them.
- **Open Nova instead of Fisker's home** at start, with a switch.

### 4.6 Climate

What is possible on the ICC, found by the climate checks:

- The **strip's touch items** can be pressed by writing touches to `/dev/input/event1`
  (`icc/ClimateStrip.kt`). Recorded positions along the strip (0–1280): **Link 31, A/C 340, Front defrost 563,
  Rear defrost 755, Mute ~988, Passenger unlink 1274.**
- Temperature and fan are physical buttons to the car: **not** pressable, and their values aren't readable.

Built on that:

- **Nova climate strip** (`icc/ClimateOverlay.kt`): Nova's own slim strip over Fisker's on display 1, in the
  visible 66 px band: Link · A/C · Front · **⇄ swap** · Rear · Mute · Passenger. Each button lets touches through
  for a moment and presses Fisker's button underneath. **Swap** goes to Fisker's strip, where a **small swap button
  stays in the middle** to come back. Mode is remembered. Confirmed working on the car.
  (Since the climate bar redesign the strip has no swap button: quick settings' **Climate bar** tile swaps Driftwood's
  bar and Fisker's, `icc/ClimateBar.kt`; Fisker's only while its launcher is installed and shown, else Driftwood's stays.)
  On the **Stock** look the same window shows it as the car's own strip (`icc/StockStripPages.kt`, `icc/StockStripFace.kt`),
  with a thin scroll bar and two more views beside it: seats, wheel, A/C, AUTO, recirculation and air; then minus and plus,
  MAX A/C and Climate. It goes back to its first view 20 s after the last touch, and when the screens go dark. A value that was just sent
  shows in its place at once; words come up only for what can't be seen there. If that one ever fails, today's strip takes its place until Driftwood starts again.
- **Climate tab** in the dock (big tiles) and a **Climate card** on the Car screen.

### 4.7 Look and feel

- **Settings** as collapsible cards; all test tools under **About, Developer options**.
- **Dock position** slider (live) so the dock sits just above the climate strip.
- Big album art on the Media screen.
- Screen test (labels on displays 1 and 2) to identify screens. In Park, standing still; the labels go when that ends.
- Driver display test (the owner's own car, Park only, 20 s at most per go, after the driver's own tick): a still card with
  named fields on display 2, to learn whether and in which look (normal, a trip running, charging) the driver display's own
  picture lets something under it be seen. The window is never more than 1280 x 360, but Android paints every window there into
  one picture of 1280 x 400: 40 lines more than the driver display has. That is why it is so short. What was tapped is kept
  over a sleep until "Start over".

### 4.8 Speed

- Optimised `iccFast` build instead of debug.
- Nova **compiles itself ahead of time** after each update (`cmd package compile -m speed`), once per version.
- **Speed up all apps** (Developer, Memory): compiles every installed app in the background.
- **Free memory** button and **free memory when Nova starts** (`am kill-all`, at most every 10 minutes).
- Owner's verdict on 0.1.0 build 47: settings and scrolling noticeably faster; overall slightly.

### 4.9 Developer tools (Settings, About, Developer options)

ADB status and permissions · car data dump · display check · screen test · car controls test (Alexa route, closed) ·
climate check, climate apps check, Fisker car controls check, record climate touches, listen to climate buttons ·
media sources check · home screen · stream test (Nova Box) · newer Android check · crash report · memory · app
library · install an app · commands, Wi-Fi and reverse bridges · back button setup · system screens · network
check · car probe. Each check uploads its report to the server (`/api/box/probe`).

---

### 4.10 For CoastPlay: car data and settings (`icc/CarDataProvider.kt`, `icc/SettingsProvider.kt`)

Both providers answer only CoastPlay signed with its maintainer's certificate (`CoastPlayInstall.MAINTAINER_CERT`);
anything else gets a SecurityException.

- **Car data**, read only: `content://org.oceanlive.nova.cardata/now`, rows (key, value), polled.
- **Settings**: `content://org.oceanlive.nova.settings/settings`, rows (key, value, type), all values as text:
  - `schema` (int, now 1: raised when a key or value changes meaning);
  - `carButtonsOn` (boolean, "true"/"false"): Settings' "Use the car's buttons";
  - `carButtons.<BUTTON>` for each `CarButtons.Button`: a rocker's `CarButtons.Rocker` name (type rocker) or a push
    button's `CarButtons.Action` name (type action); `carButtons.<BUTTON>.flip` (rockers, boolean);
    `carButtons.<BUTTON>.long` (push buttons, action held 800 ms, NOTHING for none);
  - `carKeys.<code>` (action) for each key Settings lists or the owner mapped, defaults included;
  - `ambientLightOn` (boolean) and `ambientLightBrightness` (int, 0..15): Settings' "Ambient lighting";
  - `fiskerLauncherHidden` (boolean, read only; null while not known or not on this car).

  `update()` on the same URI with ContentValues (key -> value) changes any of them except the read-only ones, through
  `CarButtonsRunner` like Settings itself (so it acts at once and Settings shows it); `carKeys.<code>` takes any code
  1..65535. Every key and value is checked first: one unknown key, read-only key or value that isn't allowed fails the
  whole update (IllegalArgumentException) and nothing is written. Only values that differ from the ones in force are
  written: sending the same value again changes nothing. A real change of `carButtonsOn` turns the switch, but never
  counts as the owner's choice: false is saved, true goes back to the default (`CarButtons.savedFromCoastPlay`). While
  Fisker's launcher is shown the buttons then act only if the owner turns the switch on in Driftwood's own Settings
  (`/claimed` says what acts now). Writing uses its own check
  (`SettingsProvider.writeAllowedOf`), today the same apps as reading.

  The ambient lighting goes through `AmbientLightRunner.save`, so Driftwood sends it at once and stays the only one that
  keeps sending it. CoastPlay's slider writes both keys. Unlike `carButtonsOn` this is the owner's choice: it is saved
  even when it is the default in force and nothing was saved yet, so it is sent next to Fisker's launcher too
  (`SettingsProvider.ambientToSave`). A brightness outside 0..15 is refused (the car would keep its low 4 bits).
- **Claimed**: `content://org.oceanlive.nova.settings/claimed`, rows (kind, id, action, long): what Driftwood acts on
  now, so CoastPlay can leave those alone. Only presses that reach Driftwood are listed, or nobody would act on them:
  - kind `button` (id a `CarButtons.Button` name): while the button poller gets answers from the vehicle-data bridge and
    `FiskerLauncher.defaultMayAct`;
  - kind `key` (id the key code, the keys `CarKeys.decide` takes): while a Driftwood window has the key focus
    (`KeyFocus`: the car sends its keys to the focused window), or, from 2.5.2, while Driftwood reads them in the car's log
    (`CarKeyLog.takes`), whichever app is in front; never while Fisker's launcher is shown (its input service gets
    them first). Volume keys only while the bridge answers. A media key that only does its own thing goes on to the
    media session and isn't listed. From the log: only codes from 284 up, and no key whose action is NEXT_TRACK, PREVIOUS_TRACK
    or PLAY_PAUSE while those are CoastPlay's: with CoastPlay on screen (its app in front, or its drive window up) or
    another app in front, while CoastPlay is what played last and its media session doesn't say it takes them (PlaybackState
    actions: next, previous, and play / pause). With those actions Driftwood lists the track keys there and sends them to
    that session. So over CoastPlay the volume keys are usually listed now, and the track keys come and go as CoastPlay comes
    on screen and leaves it. For up to a second after it came on screen Driftwood still acts on a track key that the last answer
    listed: CoastPlay leaves it alone until it has read again.
    What a row means hasn't changed (`schema` stays 1): listed, Driftwood acts on it; not listed, it doesn't.

  Empty while `carButtonsOn` is false.
- **Keys from CoastPlay's window**: `call("carKey", extras)` on the same authority (writing's check). The car sends its keys
  to the focused window; with CoastPlay in front, CoastPlay passes on every key of the car's (code 284 and up) that it
  doesn't use itself: `code`, `action` (0 down, 1 up), `repeat` (ints) and `eventTime` (long, the event's own). It goes
  through `CarButtonsRunner.onKey` like a key at Driftwood's own window, and `CarKeyOnce` keeps it and its line in the
  car's log to one act. Answer: `taken` (boolean). A Driftwood without it answers null.
- **Changes**: the broadcast `org.oceanlive.nova.settings.CHANGED` when any of these settings change, here or in
  Settings, when Fisker's launcher is found shown or hidden, when the poller, the key focus or the reading of the car's
  log starts or stops, and, while that log is read, when CoastPlay comes on screen or leaves it, or its media session starts
  to play behind another app or changes what it takes (changes within 0.3 s are one). It carries nothing: read both URIs again. Sent only to CoastPlay's packages signed
  with the maintainer's certificate, and only to a receiver registered while CoastPlay runs (`registerReceiver`,
  exported on Android 13 and later). Both URIs are still notified (`notifyChange`) as well, for CoastPlay versions that
  watch them; that goes once CoastPlay uses the broadcast, because any app may observe those.

## 5. Tried and ruled out

### 5.1 Driver display from Android

The screen test showed display 1 is the climate strip and display 2 goes nowhere. QNX draws the driver display
itself; Android only has Harman's navigation-feed interface, which needs a Fisker-only permission. **Nova on the
driver display needs SuperNova's video card.** (Rule: never force Android over QNX's driver display; warning lights
stay visible.)

### 5.2 Car controls through Fisker's Alexa handler

Fisker's app has Alexa car-control endpoints: **California Mode (all windows), air recirculation, ambient light
(on/off, brightness 1–10), passenger seat (1–4)**; climate endpoints exist only in test data. Nova's messages were
delivered but **skipped**: the receiver requires `com.amazon.alexaautoclientservice.ping`, a **signature**
permission. Closed.

### 5.3 Climate values

Not in the log, vehicle HAL dump refused, car service HVAC needs a signature permission. Nova can't show
temperature or fan on the ICC.

### 5.4 Newer Android on the ICC

Kernel 4.9 and audio HAL 2.0 cap it at **Android 10 Automotive**; it would drop Fisker's app (climate strip,
charging, radio) and needs a way to write slot A that we don't have. **Not pursued:** a newer Android comes with
the Nova Box and SuperNova instead.

### 5.5 QNX

QNX runs the driver display, warnings and probably the camera, and boots before Android through Intel's signed
chain. Not touched. If ever revisited: a full flash backup first, read-only research, and SuperNova's own warning
display.

Owner's notes (16 Dec 2026), matching the static analysis above:
- The bootloader that matters is QNX's, not Android's: QNX boots first and starts Android as a **guest** OS (a
  virtual machine) on top of it. Android's own fastboot/bootloader is never in charge of the hardware.
- The Android guest is **always running** while the car is awake; it is never stopped and started per screen.
- It is an early Android Automotive build (Android 8.1 with the car service; it reports
  `android.hardware.type.automotive`). Apps made for today's AAOS cars often want Android 10 or newer, e.g. Prime
  Video's automotive build picks its car player only on Android 10+, so they can't run fully here.

What follows from it: the driver display, warnings and the cameras sit on the QNX side, out of Android's reach; and
any change to Android's own partitions has to pass QNX's check of the guest first.

### 5.6 Other

- AutoKit as the Nova Box route: too laggy, and dependent on OV Loop's software.
- `lshal`, `/proc/cmdline`: refused to shell.

---

## 6. Server (hardware.oceanlive.org)

Cloudflare Worker `ocean-live-hardware` with R2 bucket `nova-releases` (repo Fisker-Ocean-Apps, `hardware/`).

| Endpoint | What |
|---|---|
| `POST /api/admin/releases?target=app-icc&version=&label=&channel=` | Publish an ICC build (release key, app-icc only) |
| `POST /api/box/probe` | A Nova report (text), stored under `probe/`; **40 per hour per network** (was 10) |
| `GET /api/apps?id=`, `/api/apps/file` | The approved app library |
| `POST /api/admin/apps` | Add an APK or a link entry (with `size`) |
| `POST /api/admin/apps/allow` | Approve a library ID |
| `GET /api/store/catalog` | The F-Droid catalog for the ICC |
| `POST /api/admin/store` | Upload a new catalog (release key) |

The catalog is built by `hardware/tools/build_store_catalog.py` from F-Droid's `index-v2.json`. A weekly refresh
job wasn't added (blocked); rebuild by hand for now.

---

## 7. Tools and captures

| Tool | Where | What |
|---|---|---|
| Pico meter | `tools/pico-meter/` | A Pico as a multimeter (ADC, continuity) |
| ICC ADB relay | `tools/icc-adb/icc-adb-relay.py` | Reverse bridge endpoint on a computer (port 80) |
| Stream test | `tools/stream-test/` | H.264 server for the Nova Box latency test, with tagged taps; car side is Nova's Stream test |

**CAN captures (from a partner, listen-only):** the tap point carried only one message, **0xE9**: CRC-8
(polynomial 0x1D, init 0x00, xor 0xF0) over bytes 1–7 in byte 0, a 4-bit counter in byte 1 (0xF0 + n), bytes 6–7 most
likely **HV pack voltage × 0.01** (~399–409 V), byte 5 load-related. Not gear, doors or seats: those need a main bus.

---

## 8. Rules we keep

- Android and add-ons never transmit on the car's CAN directly; SuperNova's supervisor sends allowed comfort
  commands and its hardware gate blocks anything that moves the car.
- Mandatory telltales stay; no video on the driver display; never force Android over QNX's driver display.
- No crafted or test-key update packages; no exploits to break into locked systems.
- Never upsize fuses; no seat-sensor or airbag spoofing.
- The private install contact, the owner's VIN, Bluetooth MAC, hardware UID and keys stay out of the repo.

---

## 9. Open items

1. **Nova Box stream test**: tap-to-picture latency on the car decides the Nova Box (RK3576 board, Y-cable
   install like AutoKit's, viewer on the ICC).
2. **Main-bus CAN capture** (OBD or gateway): climate state and commands, gear, warnings for SuperNova.
3. **ABRP crash**: read the crash report.
4. **Dock position default**: the owner's slider value.
5. **Cars on Fisker's 2.2**: SuperNova (or a main-screen-only "SuperNova Lite"); optionally a read-only look at
   the engineering menu for an owner-reachable switch.
6. Weekly store catalog refresh.

---

## 10. Where things are

App (`android/app/src/main/java/org/oceanlive/nova/`):

| File | What |
|---|---|
| `icc/LocalAdb.kt` | ADB client to 127.0.0.1:9250 (grants, logs, bridges; not installs) |
| `icc/Grants.kt` | Permissions, free memory on start, compile once per version |
| `icc/HeadUnit.kt` | Car API sensors, Fisker log reader, range learning |
| `icc/AppUpdates.kt`, `update/Updater.kt` | OTA |
| `icc/AppLibrary.kt`, `icc/AppInstaller.kt`, `icc/Store.kt` | Apps |
| `icc/BackButtonService.kt`, `icc/DriveOverlay.kt` | Floating buttons, Nova in Drive, Fisker/Nova switching |
| `icc/ClimateStrip.kt`, `icc/ClimateOverlay.kt`, `icc/ClimateBar.kt` | Climate strip touches, Nova's strip, the Climate bar choice |
| `icc/AlexaCarControl.kt`, `icc/FiskerCarControl.kt` | The closed Alexa route and its check |
| `icc/CarProbe.kt`, `icc/ScreenTest.kt`, `icc/StreamTestActivity.kt` | Checks and tests |
| `icc/InlayTest.kt`, `icc/InlayTestRules.kt`, `icc/InlayCard.kt`, `icc/InlayDisplay.kt`, `icc/InlayGuard.kt`, `ui/InlayTestPage.kt` | The driver display test |
| `icc/RemoteDiag.kt`, `icc/RemoteRead.kt` | Remote diagnostics, and what of it may run outside Park |
| `media/Media.kt`, `media/BluetoothAudio.kt`, `media/BtDevices.kt`, `media/ArtLookup.kt` | Media and Bluetooth |
| `ui/AdbScreen.kt`, `ui/CarProbeScreen.kt`, `ui/SettingsScreen.kt` | Settings and developer tools |
| `ui/ClimateScreen.kt`, `ui/ClimateCard.kt`, `ui/StoreScreen.kt`, `ui/BluetoothPanel.kt` | ICC screens |

Build for the car: `BUILD_NUMBER=<n> gradle :app:assembleIccFast -PnovaMinSdk=26`, then publish to target `app-icc`
with `version` = the APK's versionCode.
