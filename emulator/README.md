# ICC-Emulator

[Optional cockpit, scenario controls and trace replay](lab/README.md)

Android 8.1 emulator kit shaped like the Fisker Ocean's head unit: its screen sizes, a simulated car with the full vehicle-property catalog, and the VHAL bridge text protocol on 127.0.0.1:8899. Test apps for the Ocean without a car. No Fisker software included; bring your own image if you have one.

A way to run and test apps made for the Fisker Ocean's centre screen computer (the "ICC") on an ordinary Android
emulator, without the car.

The kit gives you:

- an Android 8.1 (API 27) x86_64 emulator (Android 9, arm64, on Apple-chip Macs: see below) set up like the ICC where an emulator can be: a 1080x1920 portrait screen
  at 128 dpi, a 1280x400 second display for the climate strip and a 1280x400 stand-in for the driver display;
- a simulator app that plays the car underneath: it serves the vehicle property bridge on `127.0.0.1:8899` with
  the car's full property catalog, keeps settings, reacts to climate presses, moves windows, drains and charges the
  battery, and has a control panel for gear, speed, battery, charging, outside temperature, windows and locks;
- optional bring-your-own-image tools, for people who have a copy of their own car's software and want its apps in
  the emulator (nothing from such an image is part of this kit).

It is not the car's software and does not contain any of it. See [What is not included](#what-is-not-included).

## Requirements

- The Android SDK with the command-line tools (`sdkmanager`, `avdmanager`), `platform-tools` and the `emulator`.
  Android Studio installs all of these; set `ANDROID_HOME` to the SDK folder.
- The system image `system-images;android-27;default;x86_64` (the scripts download it). On Apple-chip Macs and ARM Linux the
  scripts use `system-images;android-28;default;arm64-v8a` instead: Android 8.1's arm64 image hangs and crashes on
  Apple chips. If Android 9 doesn't boot either, try `scripts/create-avd.sh --force --api 30`. The simulator and the
  bridge behave the same on any of these; only the Android version differs from the car. The `google_apis` image
  works too (`create-avd.sh --google-apis`), but it doesn't allow `adb root`, which a few setup steps use, and for API 27 on
  Intel and AMD computers it exists only as 32-bit x86, so an app with x86_64 libraries alone won't install on it.
- Hardware acceleration: KVM on Linux, WHPX on Windows, Hypervisor.framework on Macs (Intel or Apple chip).
- A JDK 17 to 27 to build the simulator app. Android Studio's bundled JDK is fine, and `scripts/build.sh` finds it.
- For the scripts: bash 3.2 or later (Linux, macOS, Git Bash or WSL) or PowerShell on Windows; `nc` is handy for talking to
  the bridge from the computer.

## Quick start

macOS or Linux (paste these as they are):

```sh
git clone https://github.com/JusticeRox98577/Driftwood
cd Driftwood/emulator
scripts/create-avd.sh
scripts/build.sh
scripts/start.sh
```

- `create-avd.sh` is needed once: it makes the AVD "icc-sim".
- `build.sh` builds the simulator app. It uses `$JAVA_HOME` or finds a JDK 17 to 27 by itself (Android Studio's
  bundled one works).
- `start.sh` boots the emulator, adds the displays, installs and starts the simulator. It builds the app first
  (quick when nothing changed), so the emulator always gets the version in this folder. It stops with a message when
  the emulator goes away, doesn't finish starting in 5 minutes, or the bridge doesn't answer. Run it again while the
  emulator is open to update the simulator app in it.

Windows (PowerShell): `scripts\create-avd.ps1`, then `scripts\start.ps1`.

Then, from the computer:

```sh
scripts/bridge.sh GETI 557844999
scripts/bridge.sh SIM GEAR D
scripts/bridge.sh SIM SPEED 50
```

The first answers `OK 2` (start.sh forwards port 8899 to the emulator). `bridge.sh` is a small wrapper around
`nc`. To use `nc` yourself, keep its input open for a moment, like
`(printf 'GETI 557844999\n'; sleep 1) | nc 127.0.0.1 8899`: macOS's `nc` closes its sending side when the input
ends, and adb's port forward takes that as a hang-up, so a plain `printf ... | nc` gets no reply on a Mac.

Options of `start.sh`: `--tz <zone>` (default UTC), `--no-boot` (set up an emulator that is already running;
`ANDROID_SERIAL` picks one of several, never a phone),
`--apk <file>` (also install your app), `--wipe`, `--headless`, `--adb-tcp` (see [ADB on port 9250](#adb-on-port-9250)).

## The emulated hardware

| | ICC | This emulator |
|---|---|---|
| Android | 8.1.0, API 27, automotive build with the car service | 8.1.0, API 27, phone build (no car service) |
| CPU | x86_64 (32-bit x86 too), 4 cores, no ARM translation | x86_64, 4 cores |
| Main display (id 0) | 1080x1920, apps get 1080x1804 | 1080x1920 |
| Density | 128 dpi in the vendor settings (not checked at run time) | 128 (`wm density 128` after boot) |
| Display 1 | 1280x400 climate strip; only the top ~66 px show and take touch | 1280x400 overlay display |
| Display 2 | 1280x400 output that shows nowhere | 1280x400 overlay display, used as the driver display stand-in |
| Driver display | owned by the car's other operating system; Android has no surface there | see display 2 |
| Locale / time zone | en-US / not set in the image | en-US / UTC unless `--tz` |
| WebView | Chromium 61 | whatever the API 27 image ships |

Overlay displays are what Android 8.1 offers for extra screens (Developer options > Simulate secondary displays).
They appear as floating windows over the main screen, their ids are given in the order they are created (1, then 2),
and their names start with "Overlay". You can change them with
`adb shell settings put global overlay_display_devices "1280x400/128\;1280x400/128"`. They cover part of the main screen and take its
touches there: `scripts/screens.sh off` hides them, `climate` leaves the climate strip's, `all` brings both back.

## The bridge (127.0.0.1:8899)

One text command per line and one reply line for each. A connection can carry one command or many (Driftwood sends
all its reads at once and then reads the replies in order); it closes when the client closes it, or after 1.5 s
without a command. Replies are `OK`, `OK <value>` or `ERR <message>`. Property ids are decimal.

| Command | What it does |
|---|---|
| `GETI <id>`, `GETF <id>` | read a global property (int or float). Adding an area to a global property is an error. |
| `GETI <id> <area>`, `GETF <id> <area>` | read a zoned property |
| `GETBY <id>` (also `GETB`) | read a bytes property, as hex |
| `GETG <type> <id> [area]` | typed read: `I`, `F`, `B` or `V`. Without the type letter: an index error. |
| `SETI <id> <value>`, `SETF <id> <value>` | write. The third word is always the value, so `SETI <id> 0 5` writes 0. |
| `SETB <id> <hex>`, `SETG <type> <id> <value>` | bytes write, typed write |
| `LIST` | every property to the log, tag `VHALBRIDGE`; replies `OK listed 1932 to logcat` (the car says 1950) |
| `WATCH [<id>\|ALL]`, `UNWATCH [<id>\|ALL]` | log each change as `event <id> <hex> area=<a> = <value>` (tag `VHALBRIDGE`) |

Like the car (seen on a car):

- write-only command properties (for example `FISKER_BUS1_ICC_LEFRNTWINCTRL`) answer a read with an `ERR` that
  names `InvocationTargetException`;
- `SETI <id> 0 <v>` writes 0 (the third word is the value);
- `GETG <id>` without a type letter fails with an index error;
- `LIST` replies `OK listed <n> to logcat`.

The simulator's own choices (not checked on a car):

- status properties refuse writes with an `ERR`;
- an unknown command answers `ERR unknown command <word>`;
- the line `LIST` logs for each property (`<id> <hex> <name> type=… area=… access=…`) and the `WATCH` event line
  are the simulator's own formats;
- the error texts after `ERR`. Clients should only rely on `OK` and `ERR`.

Commands only the simulator has (for test scripts; the car's bridge has none of these):

| Command | |
|---|---|
| `SIM STATE` | one line with gear, speed, battery, charging, outside temperature, locks and windows |
| `SIM GEAR P\|R\|N\|D`, `SIM SPEED <km/h>` | the car moves only in D or R, easing to the speed at about 10 km/h per second |
| `SIM SOC <pct>`, `SIM PLUG 0\|1`, `SIM CHARGE 0\|1` | battery, cable, charging (in P only, up to the charge limit) |
| `SIM OUTSIDE <C>` | outside temperature now (the panel's slider sets a target it drifts to instead) |
| `SIM WINDOW <fl\|fr\|rl\|rr\|ql\|qr\|tailgate> <pct open>` | move a window |
| `SIM LOCK 0\|1`, `SIM BODY 0\|1` | lock state; whether body requests act (below) |
| `SIM ROAD 0\|1` | Driftwood's Road view demo (beta): four cars (one braking now and then, a truck, a lane change), lanes, a gentle bend and the cruise gap on the driver-assist properties, moving while in D. Its codes mirror Driftwood's unconfirmed `road/RoadDecode.kt` guesses. Off puts them back to 0 |
| `SIM RESET` | every property back to its default, and the simulated car back to how it starts (P, stopped, not plugged in, locked, windows closed, body requests off) |

## What is simulated

Every one of the 1932 vendor properties in the catalog can be read (unless it is write-only) and starts at a
default. The behaviour below is the simulator's own model; it is driven through *roles* in the catalog
(`"climate.ac": "FISKER_BUS1_ECC_ACSTS"`), so a catalog can point a role at another property.

- **Settings keep the value written.** A setting reads back what was last written, and its status/feedback
  properties are updated too where the names make the pairing clear (for example `FISKER_BUS1_ICC_MAIVOLSET` ->
  `FISKER_BUS1_AMP_MAIVOLSETSTS`; 78 settings are paired). Two of these are as confirmed in a car: the airflow mode
  (`FISKER_BUS1_ICC_DRVRBLOWMODREQ`, both sides follow) and the ambient lighting (`FISKER_BUS1_ICC_SETATMLAMPBRI` and
  `FISKER_BUS1_ICC_ATMLAMPOPENCMD`, reported by the overhead console).
- **Climate.** A climate button press is the "climate request" marker `FISKER_BUS1_ICC_ECCSYSSWTCMD = 1` followed
  by the button's property, as on the car. Without the marker just before it (within 1 s), a press does nothing.
  The marker also turns the climate on. A/C, AUTO, recirculation, front and rear defrost and wheel heat toggle on
  each press; fan (1..7) and seat heat (0..3) take a level; a manual fan level leaves AUTO. Temperatures apply
  without the marker, and so does mute (`FISKER_BUS1_ICC_MUTECTRL` 1/0).
- **Windows** move over about 4 s, on the scales measured on the car: door windows 0 = closed, 96.5 = fully down;
  rear quarter windows reversed, 127.5 = closed, 0 = fully down. The window status properties read 0 when closed.
- **Body requests** (window, lock and California mode requests) are accepted but change nothing, which is what the
  real car does with them. Turn on "Body requests act" in the panel (or `SIM BODY 1`) to have them act; the codes
  they then use (`windowRequestCodes`, `lockRequestCodes` in the catalog) are guesses.
- **Gear and speed** from the panel. Speed, gear code (as in the car: 1 P, 2 N, 3 R, 4 D), odometer.
- **Battery**: usable and shown %, energy left, range, pack power and current. It drains while driving
  (20 kWh/100 km), charges at 11 kW when plugged in and charging in P, and stops at the charge limit
  (`FISKER_BUS1_ICC_SETCHRGENDSOC` sets it).
- **Outside temperature** drifts toward the panel's target (0.5 °C a minute).
- **Locks** from the panel; central lock and driver door lock status.
- **Car clock** properties follow the emulator's clock.

Numbers and codes that aren't known from the car are marked "guess" in `catalog.json` (`sim` section): seat heat
status codes, lock codes, the window "open" status code. The charge state code is a guess too.

## The catalog

`sim-app/src/main/assets/catalog.json` holds, for each property: id, hex, name, type, area, category, direction
(status, request, raw frame, HAL), access (`read`, `write`, `read_write`), a default, the feedback properties of
a setting, and for some a unit and a label. Access comes from the direction and the name: requests that look like
one-shot commands (names ending in CTRL, CMD, REQ, BTN, PULSE or TRIG, or in `_REQ` followed by a number) are
write-only; other requests are settings. Only `FISKER_BUS1_ICC_LEFRNTWINCTRL` and `FISKER_BUS1_ICC_SETATMLAMPBRI` are
confirmed write-only; the rest is inferred.

Where it comes from: the property list itself (ids, names, types, global or zoned) is the car's vehicle HAL vendor
property list. Everything else (category, direction, access, defaults, which status properties a setting updates,
units and labels) is this project's own analysis, from the names and from tests on a car; what was checked on a car
is marked confirmed, the rest guess.

The simulator loads, in order: `/sdcard/icc-sim/catalog.json`,
`/sdcard/Android/data/org.oceanlive.iccsim/files/catalog.json`, then the bundled one. A broken file is skipped (see
`adb logcat -s IccSim`). The format is the same, and any field may be left out (type then comes from the id).

`tools/gen_catalog.py` makes the catalog from a property list CSV (columns
`id_hex,id_decimal,name,type,area,category,direction`):

```sh
python3 tools/gen_catalog.py --csv my-properties.csv --out sim-app/src/main/assets/catalog.json
```

It stops when a name it uses for a role or a pairing isn't in the list (a typing mistake would silently lose that role);
add `--allow-missing` for a list of your own that is shorter.

## Pointing an app at it

Any app on the emulator can use the bridge exactly as on a car that has it: open a socket to `127.0.0.1:8899`,
send one line, read one line. From the computer, `adb forward tcp:8899 tcp:8899` (start.sh does it) and use
`127.0.0.1:8899` there.

### Driftwood

1. Get a **debug** build of Driftwood for Android 8 (x86_64). Release builds don't react to the emulator.
2. Install it with the emulator: `scripts/start.sh --apk path/to/app-debug.apk`.
3. start.sh sets `debug.nova.icc_sim=1`. Debug builds of Driftwood then treat the device as an ICC (other builds
   ignore the property). On a real ICC this changes nothing: the car is already recognised as one.
4. The climate strip goes to display 1. Driftwood's own driver display picker skips displays whose name says
   "overlay", so choose display 2 by hand in Driftwood's settings.

What works: the bridge (probe, live data, climate presses and fan, which Driftwood allows in any gear), the
climate strip display, screens that read the bridge.

What doesn't, and why:

- **Gear, speed and ignition from the car service.** On the car Driftwood reads them through Android's car API
  (`android.car`, CarSensorManager: speed, gear, ignition). The API 27 emulator images are phone builds without
  the car service, and an app can't provide that API to another app. So Driftwood sees no gear on the emulator,
  and every write that needs the car in Park (camera view, other head-unit settings) is refused, as it would be on
  a car whose gear isn't known. The simulator's gear and speed are only on the bridge (`FISKER_BUS1_VCU_GEARSIG`,
  `FISKER_BUS1_ESP_VEHSPD`). Android's automotive emulator images start at API 28, which is newer than the car.
- **Values from the car's log.** Driftwood also picks up gear and battery values from log lines written by the
  car's own services. The simulator doesn't write those lines.

### ADB on port 9250

On the car, Driftwood talks to `adbd` on `127.0.0.1:9250` without a key. That port is not part of the stock ICC
software (it came with a later third-party update), so the emulator doesn't have it by default.
`start.sh --adb-tcp` moves the emulator's adbd to TCP 9250 inside the emulator and reconnects through the emulator
console (`redir add tcp:19250:9250`, then `adb connect 127.0.0.1:19250`), and sets the bridge's port forward again on
that connection. Two caveats, not tested on every
emulator version: the computer's adb can lose the emulator while adbd restarts, and adbd may ask for a key
(`ro.adb.secure=1`), which Driftwood's client doesn't answer.

## Bring your own image (optional)

If you have a copy of your own car's ICC software, you can put its apps in the emulator:

```sh
byo-image/extract.sh /path/to/your/system      # a mounted system folder, a system image, or its system_a.0* pieces
byo-image/extract.sh /path/to/your/system --props your-properties.csv
byo-image/install-local.sh --list
byo-image/install-local.sh --only SomeApp
byo-image/install-local.sh --catalog           # use your property list in the simulator
```

Everything goes into `local/`, which git ignores. The image itself is only read. Each run replaces the APKs of the
run before. Split pieces are joined in `local/work` first (as much free space as the image, given back afterwards), and
a missing piece or a cut-off image is refused.

- Use only an image of a unit you own.
- Never commit, publish or share anything from `local/`.
- The car's apps expect to run as system apps signed with the car's key, and expect the car's own services. On
  the emulator many of them won't install or won't start. That is expected.

## Limits

- This is a simulator of the car's behaviour underneath the apps. It is not the head unit, and it doesn't recreate
  any of the car's own screens.
- The car's bridge listed 1950 properties; the catalog has the 1932 vendor properties (the standard Android ones
  are left out).
- The `WATCH` event format and the `LIST` log lines are the simulator's own and haven't been compared with the car's.
- Defaults, units and codes not confirmed on a car are guesses (marked in the catalog).
- Overlay displays sit on top of the main screen; touches on them go to the overlay window. The real climate strip
  only shows and takes touch in its top ~66 px.
- Network rules, the modem and the car's other operating system are not simulated.

## What is not included

No software from Fisker, Harman, TomTom or any other supplier: no system images, apps, libraries or code from them,
and no screens, artwork, logos or text from them. No keys, certificates or passwords. No data about any particular
car. The property catalog is data: the vehicle HAL's property names, ids, types and areas, and this project's own
notes on them (see [The catalog](#the-catalog)).

This project is not affiliated with or endorsed by Fisker, Harman or TomTom. Names are used only to describe what
the kit is compatible with.

## Layout

```
README.md, LICENSE
scripts/       create-avd.sh / .ps1, start.sh / .ps1, build.sh, bridge.sh, device.sh (shared)
sim-app/       the simulator app (its own Gradle project)
  src/main/assets/catalog.json   the property catalog
  src/main/java/.../core/        protocol, catalog, values, behaviour (plain Kotlin, unit-tested)
tools/         gen_catalog.py
byo-image/     extract.sh, install-local.sh
local/         your own files (git-ignored, made by byo-image/extract.sh)
```

## Building and testing

```sh
cd sim-app
./gradlew testDebugUnitTest      # protocol, catalog, climate, windows, battery
./gradlew assembleDebug          # build/outputs/apk/debug/icc-sim-debug.apk
```

The project brings its own Gradle (9.9.4, through `./gradlew`) and uses the Android Gradle Plugin 9.5.3 with its
built-in Kotlin, and no libraries besides Kotlin's standard library (JUnit and org.json for tests only).

## Contributing

- Keep it free of supplier software and of anything copied from it: write the behaviour yourself, from what you
  can observe on your own car.
- When you confirm a value on a car, change the catalog (or `tools/gen_catalog.py`), remove its "guess" note, and
  say in the pull request how it was checked.
- Never add data about a particular car: no VIN, no ids, no keys, no personal details.
- Add a unit test for any protocol or behaviour change; `./gradlew testDebugUnitTest` must pass.
- Shell scripts: keep them POSIX-friendly bash and check them with `bash -n`.

### Driver position simulation

The sim app's JVM tests include a virtual seat, mirrors and steering column. Run
`cd sim-app && ./gradlew testDebugUnitTest --tests '*PositionLabTest' --tests '*SimulatedPickupTest'`
from this directory. The tests model explicit driver selection, an opt-in countdown after climate,
manual interruption and losing Park or connectivity. They use synthetic counts and never connect
to an emulator, a bridge or a vehicle. No automatic adjustment is added to the production app.
