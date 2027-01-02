# Nova app

The Android app on the SMARC module (RK3568). It is the box's home screen: what the driver sees when Nova
has the center screen. Code: `android/` (Kotlin, Jetpack Compose). Protocol: [software.md](software.md),
"Nova link".

Status (Nov 2026): **first version builds; protocol and logic unit tested against the firmware's own
frames.** Not yet: the Ocean's CAN signals (not
identified yet), touch (comes from the video card once cable #28 is understood).

## What it does

| Part | Where | What |
| --- | --- | --- |
| Nova link | `link/` | COBS + CRC-16 frames, every message type, the session: a heartbeat every 100 ms saying whether the app wants Nova on screen, HELLO, shutdown acknowledgement (once Android really shuts down). Pure Kotlin, no Android |
| Link service | `NovaService.kt` | Foreground service started at boot. Owns the supervisor UART, runs the session on one thread, reconnects if the port goes away |
| Car data | `car/Signals.kt` | DBC-style signal decoder (Intel and Motorola bit order, scale, offset). The table of Ocean signals is **empty** until the frames are identified on a car; the dashboard shows only what is known, never a guess. The app asks the supervisor (CAN_FILTER) for exactly the frames in the table |
| Driving rules | `car/Driving.kt` | CarPlay-style: every app opens at any speed except video apps (the video list, or category video), games, photo viewers and web browsers, which open only in Park and are covered by Nova while driving is confirmed (`car/AppKinds.kt`). Ocean Live apps, maps, music, CoastPlay and NewPipe's audio player always open. Unknown gear counts as moving |
| Look | `ui/Theme.kt`, `ui/Components.kt`, `ui/Icons.kt` | The oceanlive.org look: navy with the blueprint grid and drifting light, frosted rounded glass, the glowing cyan light bar, Space Grotesk and Inter (the website's font files, `res/font`), springy presses. Animations are off in the screenshot tests (`LocalMotion`) |
| Car drawing | `ui/CarDrawing.kt`, `res/raw/ocean_outline.txt` | The Ocean in side view as lines (the website's drawing, LagzDesign CC BY 4.0, credited in Settings); draws itself in |
| Home | `ui/HomeScreen.kt`, `NavCard.kt` | Clock, gear (P R N D), readiness, battery ring, the car on the light bar, the map card (opens the installed navigation app), now playing, quick controls. Climate is shown as "coming soon" until car controls exist; the Nova/factory screen switch works |
| Media | `ui/MediaScreen.kt`, `media/Media.kt` | What's playing in any app (Spotify, Apple Music...) through Android media sessions, with play/pause/skip and the driver's own row of music apps (`ui/MusicRow.kt`): it fills itself with the installed apps that offer music until the driver changes it; in Park, holding one arranges them, and "+" adds any other app |
| Demo mode | `Demo.kt` | Sample car data on the screens (labelled "Demo car"), for trying the app without Nova hardware. On by default when there is no supervisor UART; a switch in Settings. Demo data only reaches the screens; the link service, updates and flashing keep the real state. Without Nova hardware the Status tab and the screen switch are hidden |
| Car data source | `CarSource.kt` | Nova hardware: the Nova link, as always. No hardware: Demo car or OBD adapter, chosen in Settings and remembered. The top bar says which ("Demo car", "OBD adapter connected", "Looking for adapter", "Car asleep") |
| OBD adapter | `obd/` | Read-only car data from a Bluetooth LE OBD adapter on boxes without Nova hardware; see "Running on an AI box or Pulse" below |
| Turn the car | `ui/Ocean3D.kt`, `res/raw/ocean_3d.bin` | Drag the car and it turns in 3D (the website's own 3D edges from `models/ocean.glb`, projected on the canvas, far side faint), then springs back to the side view. With no turn the 3D view lands exactly on the flat drawing, so the two cross-fade. Windows are tappable when it is at rest |
| Touch the car | `ui/CarTouch.kt`, `car/CarControls.kt` | Tap a window in the drawing and its glass rolls down (again: up); the California pill drops them all. A preview until window commands reach the car (`CarControls.canSend`); when the car reports window positions (signals `win_fl`, `win_rl`, `win_ql`, `win_tg`) the glass follows the car |
| Car | `ui/CarScreen.kt` | The car with tire pressures at the wheels and a health list (12 V, gear, HV battery, tires, doors, link, screen, app version) |
| Apps | `ui/AppsScreen.kt` | Every installed Android app on rounded tiles, greyed out while driving if it isn't allowed |
| Status | `ui/StatusScreen.kt` | Supervisor, video card (links, relays, the display wake line on cable #28: held at 12 V or not, read-back level, fault; DIP switch, ICC pixel clock), the cable #28 tap result and its live frames: the same as `fw/tools/novamon.py`, on the car's screen |
| Settings | `ui/SettingsScreen.kt`, `ui/SettingsStart.kt` | A start page with one row for each category, and each category on a page of its own; OV Oops always has a category open (below). Show Nova at start, the UART path, updates (on/off, beta), the driver display (`ui/ClusterSettings.kt`) |
| Driver display | `cluster/`, `nav/`, `ui/Cluster*.kt`, `ui/TelltaleIcons.kt` | The instrument cluster on SuperNova's second video output: speed, gear, battery, power and efficiency, warning lights, turn-by-turn, the reverse camera in R. See "Driver display" below |
| Updates | `update/Updater.kt`, `link/Flasher.kt` | Checks hardware.oceanlive.org every 6 h; flashes the supervisor and video card, installs its own APK, streams Android A/B updates ([updates.md](updates.md)) |
| Electricity rates | `car/Tariff.kt`, `car/RateBook.kt`, `ui/ElectricityRates.kt`, `ui/PlanBars.kt` | Prices by hour, weekday or weekend, season and holiday, for the cost of a charge and for charging in the cheap hours (`icc/OffPeak.kt`). The US plans in `assets/rates/us_rates.txt` are made by `tools/energy-rates/make_rates.py` from [Wattalog](https://github.com/cariacou/wattalog), which has them from OpenEI's Utility Rate Database, Ratebook and the utilities' own tariffs; it says what goes in and how to refresh them before a release. A saved plan keeps its prices: one the driver didn't change offers the new ones, where the file has them. The utilities' pictures (`car/UtilityIcons.kt`, `assets/rates/icons`) are found by the utility's EIA number, never by its name, and are made by `tools/energy-rates/make_icons.py` from Wattalog; whose they are: `assets/utility-icons.NOTICE`. A ZIP code finds who delivers there, and the list starts with the ten nearest to the saved Home or else to the car (`car/UtilityAreas.kt`, `car/UtilityPlace.kt`, `assets/rates/us_zips.dat`, made by `tools/energy-rates/make_zips.py`, from Wattalog too); the place stays on the device and is not kept |
| Developer access | `DevAccess.kt` | Check-ins and lease tokens for boxes with a developer certificate ([updates.md](updates.md)) |

The screen turns with the Ocean's Revolve: a floating dock on the left in landscape, at the bottom in portrait.

Car values the screens show come from `Hub.signals` by the names in `car/Signals.kt` `CarKeys` (`soc`,
`range_km`, `tire_fl`...). Give a decoded signal one of those names and it appears; until then the screens
show a dash, never a made-up number.

**Safety stays in the supervisor.** The app only *asks* for Nova (heartbeat `wants_nova`). Reverse, a
missing gear signal, a card that isn't ready, or 500 ms without a heartbeat put the factory picture back
whatever the app does. While shutting down the app never asks for Nova.

## Driver display

SuperNova has a second video output: the SMARC's DSI1, through a second FPD-Link video card, into the
Ocean's driver display (the cluster, "IDS").
The card has a relay bypass: while Nova isn't driving it, the car's own cluster picture passes straight
through. Android sees the cluster as a secondary display, and the app shows `cluster/ClusterActivity` on
it. Status (Dec 2026): **built and tested as screenshots; no hardware yet, and not for the road:** most of the
lights such a display must have can't be read on this car yet, so the app gives the road to the car's own display
by itself (`cluster/RoadUse.kt`).

**The layouts, what must always be seen, the check of the lights against the public rules and what is missing are in
[driver-display.md](driver-display.md).** Settings, Driver display, Layout: "Map, speed, turns", Calm and Music
(`ui/ClusterThirds.kt`) in every look, and in the looks other than OV Oops also Gauges. On the car's display, 1920 x 360, the middle
third with speed, gear, battery and lights is the same in all of them. Described here is Gauges as it is on a taller display.

### What it shows (Gauges on a taller display)

Same design as the launcher: navy with the blueprint grid, frosted glass panels, the cyan light bar, Space
Grotesk numbers.

- **Centre:** the speed (large, mph or km/h), P R N D with R in amber, and the ready state
  ("Ready", "Ready · parked", "Charging", "Car is off", "Not connected"). Parked or charging, the car drawn
  in light takes the speed's place.
- **Left, power and efficiency:** a gauge from full regen (green, left of zero) to full power (cyan), the
  kW figure (regen shown negative, in green, "kW regen"), and Wh/mi or Wh/km three ways: **Now**
  (power / speed, hidden below 5 km/h), **5 min** (a rolling window) and **Trip** (since the car became
  ready). Parked it shows the last drive's average; charging, the charging power. Logic in
  `cluster/Efficiency.kt` (`Efficiency`, `TripMeter`), tested in `EfficiencyTest`.
- **Right:** the battery (%, a glowing bar, range in the driver's units). While navigating, the next turn
  takes this panel (arrow, distance, street, which app) and the battery shrinks to one line under it.
- **Top:** the warning and indicator lights, each in its own place, on a black ground, with the turn signals as arrows at the
  far ends.
- **Bottom:** time, drive mode (EARTH / FUN / HYPER); in the middle, while there are any, the warnings in words.
- **Reverse:** the camera panel takes the centre and right; speed, gear and battery stay on the left. It
  appears as soon as the gear is R and goes 1 s after leaving R (`cluster/ReverseCamera.kt`
  `ReverseGate`), so a quick R-N-R doesn't flicker. Nova draws its own distance guide lines over it.

**Resolution.** The car's driver display is 1920 x 360, and every layout has its own places for it (driver-display.md). On a taller one
Gauges is laid out in a frame 480 units tall (as wide as the display's aspect) and scaled, so it looks the same at 1920 x 720,
1280 x 480 or 1440 x 540 (`ClusterScreensTest` pictures all of them).

### The no-video rule

**The driver display never shows streaming video or any other app.** It renders only Nova's own Compose UI and
Driftwood's own map: no other apps' surfaces or activities, no media or video players, no web views, no `Presentation` of
anyone else's content, no casting or mirroring. Of the playing song it shows the still cover. The one camera picture is the
reverse camera, and only in R (plus the 1 s hold). Video in the driver's line of sight is a distraction, and the stock cluster never
shows any.

Enforced in code:
- `ui/ClusterMap.kt` is the only file that may hold a view besides the camera's, and only `NavMap`'s.
- `cluster/ReverseCamera.kt` is the only file of the driver display allowed to touch a camera, a `Surface`
  or a `TextureView`. The camera's picture is composed in one place, the camera panel, which is placed only
  when `ReverseGate` says so.
- `ClusterDisplay.pick` only takes a physical, public, landscape secondary display: never a Wi-Fi display,
  a casting target, an overlay or another app's virtual display. It launches only Nova's own
  `ClusterActivity`, which isn't exported.
- `ClusterNoVideoTest` scans the driver display's sources for media, video, web, presentation, projection
  and virtual-display APIs, and for camera code outside `ReverseCamera.kt`. `ClusterScreensTest` checks in
  every picture that the camera's picture is composed in the reverse pictures and in no other.
  `ReverseGateTest` checks the gate.
- The Nova system image must keep other apps off that display (below, "What the Nova system image must
  provide").

### Warning lights

Settings, Driver display, lists every light with a switch. Optional lights (auto high beam, Earth mode,
adaptive cruise and lane keeping available, auto hold, charge port open, frost) are on by default and can be
switched off. **The safety floor can't be switched off:** brake system fault, ABS fault, airbag/SRS, seat
belt reminder, ESC fault, power-steering fault, propulsion fault, reduced power, low 12 V battery or
charging-system fault, low HV battery, turn signals and hazards, high beam, a door or the trunk open while
moving, TPMS (kept at the owner's request), and since the check against the rules parking brake, stability control off,
emergency braking fault, collision warning, hands on the wheel and rear fog light. Their switches show locked, "Required for safety".

Why: each one tells the driver about a failed or degraded safety system, about something other road users
rely on, or about a condition the driver must act on. FMVSS 101 and UN R121 require these telltales in the
driver's view, and while Nova has the driver display, Nova *is* the driver's view: the stock cluster isn't
on screen. The list is `Telltales.MANDATORY` (`cluster/Telltales.kt`). The screen asks `Telltales.shown`,
which ignores a stored "off" for those lights, so a hand-edited or tampered settings file can't hide them,
and saving drops them too (`Telltales.sanitize`). `TelltalesTest` covers it, including a settings file
that switches everything off.

Some lights are worked out from what Nova already has: low 12 V from the supervisor (below 11.8 V), low HV
battery (10 % or less), TPMS (a tire under 212 kPa, 25 % below the 283 kPa placard), door open while
moving (above 3 km/h), and hazards lighting both arrows. The arrows follow the car's own lamps, lit and dark, and don't blink
by themselves. Values that mean nothing count as not read (`Telltales.valid`). A mandatory light nothing is read for shows a dash, not dark (`Telltales.unread`). The lights' colours are the
same in every look (`TelltaleColor`).

### Fail-safe heartbeat

If the cluster UI hangs or dies, the car's own cluster must come back by itself. The app side:

- `ClusterApp` records drawn frames (`Hub.clusterFrame`, through the Compose frame clock, every 100 ms), but only while
  `RoadGate` lets Driftwood have the display; else `Hub.clusterBack` makes the next heartbeat say "not alive".
- `NovaService` hands that to the link session. While Nova wants the driver display (one is connected and
  Settings allows it), the session sends **CLUSTER_HEARTBEAT (0x28)** every 100 ms: uptime ms u32, alive
  u8. Alive is 1 only if the UI drew a frame in the last 400 ms. Switching it off sends one last alive = 0.
  Tested in `ClusterLinkTest`.
- **Firmware (TODO, not written):** the supervisor routes the second video card's relays to Nova only while
  CLUSTER_HEARTBEAT with alive = 1 arrives at least every 500 ms. It drops them back to the stock cluster
  on alive = 0, a 500 ms gap, or any of the existing reasons (no app heartbeat, card not ready, link not
  locked, DIP switch). The message isn't in `fw/lib/novalink` yet. Older firmware ignores it (unknown types
  are ignored), so until then the relay stays on the stock cluster. When it is written, `Msg.CLUSTER_SINCE` gets that firmware's
  version: before, the app doesn't take the display on the road, and Settings says so.

### Data still waiting for CAN research

The Ocean's CAN frames aren't identified yet ([software.md](software.md), open question 1). These driver
display values have names in `CarKeys` (`car/Signals.kt`) with a TODO, and no CAN source yet: battery power
(`power_kw`, only the OBD path has it), every warning light (`tt_*`), door open (`door_open`) and drive
mode (`drive_mode`). Gear and ignition come from the supervisor's VEHICLE message, and 12 V from
STATUS. The speed in VEHICLE is always 0 so far (`report_state` in the supervisor's main.c), so the driver display shows none
(`Vehicle.SPEED_SENT`). On a real car the missing ones stay blank or dark, never guessed. The demo drive
(`cluster/ClusterDemo.kt`, a 2-minute loop through driving with turn-by-turn, a turn signal, regen,
reverse, park and charging) feeds them so the screen can be built and shown.

### Turn-by-turn

Nova has no navigation of its own, and the launcher's map card only opens a navigation app, so there was no
guidance data to reuse. `nav/NavGuidance.kt` defines a `NavGuidanceSource` interface, kept apart from the
screen, and one source, `NavNotifications`: a notification listener (`NavListener`) that reads only Google
Maps' and Waze's ongoing guidance notification and turns its text into a maneuver (`NavParse`, tested in
`ClusterLinkTest`). Text only: no pictures are taken from the other app. When nothing is guiding, the
panel is hidden.

Setup: Settings, Driver display, Turn-by-turn (on the ICC: Google Maps and Waze), **Allow**, then allow "Nova
turn-by-turn" on Android's notification access page. On the ICC their turns never go to the driver
display: Driftwood's voice stays quiet while they guide, and the Navigation card of the battery dashboard's Layout 2
can show them. Or at image setup:
`cmd notification allow_listener org.oceanlive.nova/org.oceanlive.nova.nav.NavListener`.
Without it nothing breaks: the turn panel just never appears. The wording of those notifications changes
with the app's version and language; anything not understood shows as straight ahead with the text as
written.

### Reverse camera

The picture will come from the video card's CSI capture of the centre display's stream (which carries the
factory reverse camera in R), through the Android camera API. `ReverseCameraSource` is the interface.
`Camera2ReverseCamera` is a stub that opens the first external camera on a `TextureView` (TODO: the real
camera id, size, format and crop once the capture exists; it needs the CAMERA permission, granted to the
privileged app by the image). Without a camera it says "Rear camera not available" and "Check your mirrors
and surroundings", and shows no picture: a made-up image is never shown on a real car.
`DemoReverseCamera`, a drawn driveway labelled "demo picture", is used only in demo mode, the preview and
the tests.

### Display, settings and preview

`cluster/ClusterDisplay.kt` watches displays (DisplayManager) from the launcher and starts
`ClusterActivity` on the driver display with `ActivityOptions.setLaunchDisplayId`. It is an activity rather
than a `Presentation` because a `Presentation` needs an activity's window anyway, and Compose fits an
activity. Settings, Driver display:

- **Show Nova on driver display**: on by default. Off closes it, and the relay goes back to the stock
  cluster.
- Units: miles (mph, Wh/mi) or kilometres (km/h, Wh/km).
- Turn-by-turn access (above).
- **Layout**: four small pictures to pick from (three with OV Oops), and under them "Not for the road yet" with everything
  that can't be read on this car.
- **Preview driver display on this screen**: the cluster on the main screen, in the driver display's own shape, for development on a box with
  one display or in demo mode (tap the label to close). With no car connected the preview runs the demo
  drive.
- The warning lights.

The section shows on boxes with Nova hardware, in demo mode, or whenever a driver display is connected. On the Ocean's
own computer (the ICC) it never does: Android's second screens there are the climate bar and an output that shows
nowhere (docs/icc-nova.md), so `ClusterDisplay.possible` refuses them and Settings only has Driftwood's directions on
the car's own driver display.

## What the Nova system image must provide

The app is an ordinary APK, but on the box it runs inside our Android image (the SMARC vendor's RK3568 BSP)
with these settings:

1. **UART.** SER0 (the supervisor's USART1) linked to `/dev/ttyNova`, and on SuperNova SER2 (the
   nRF9151) linked to `/dev/ttyNovaNrf`, owned by the app's group, set to
   921600 8N1 raw in `init.rc` (`stty` from the app is only a fallback: Java can't set a baud rate).
2. **Privileged app** in `/system/priv-app` with a privapp-permissions entry for
   `android.permission.SHUTDOWN`, `INSTALL_PACKAGES` (silent self-updates) and `ACCESS_UPDATE_ENGINE`
   (system updates; the app compiles against stand-ins in `android/stubs`), so the app can shut Android down when the supervisor asks. Without it the
   supervisor still cuts power, 25 s after the app's answer (30 s if the app doesn't answer), less cleanly.
3. **Default home app**: Nova (the app declares the HOME category).
4. **Display**: 1920 x 1080 on the DSI output at hdpi (240 dpi, 1280 x 720 dp), the size the screens are
   designed for. Rotation follows the Ocean's Revolve.
5. **Media access**: allow the app's notification listener at setup, so the home screen can show what's
   playing: `cmd notification allow_listener org.oceanlive.nova/org.oceanlive.nova.media.MediaListener`.
   (It reads media sessions, not notifications.) Without it the media card has an "Allow" button.
6. **Driver display** (SuperNova): DSI1 as a secondary display, landscape. Only Nova may put anything on
   it: the image's display policy must stop other apps launching activities there (the no-video rule).
   Grant CAMERA for the reverse camera capture, and allow the turn-by-turn listener if wanted:
   `cmd notification allow_listener org.oceanlive.nova/org.oceanlive.nova.nav.NavListener`.
7. **Touch**: the video card enumerates as a USB HID touchscreen (once the cable #28 decoder exists);
   Android needs nothing special for it.

## Android only

Nova is Android the whole time: **no CarPlay and no Android Auto** (decided Nov 2026). Navigation,
music and everything else are ordinary Android apps on the box, so nothing depends on a phone being
connected, and there is no Apple or Google head-unit licensing.

## Running on an AI box or Pulse

The app also runs on Android boxes without Nova hardware: CarPlay "AI boxes" that show Android inside the
car's CarPlay screen (the Ocean has CarPlay since software 2.6) and Android head units. It works on the Pulse
head unit; that is a compatibility note only, not an endorsement either way. With no Nova supervisor UART the
app notices it has no hardware and changes as below.

**What works**

- Home, Media, Apps and Settings. The layout fits 1280 x 720, 1920 x 720 (ultra-wide), 1024 x 600 and
  800 x 480 as well as the Ocean's own screen (the AI-box screenshot tests in `AiBoxScreensTest`).
- Car data from an **OBD adapter** (Settings, Car data, OBD adapter): battery %, an estimated range (marked
  "≈": battery % x usable kWh / 210 Wh per km, the battery size picked in Settings), pack temperature,
  battery power, 12 V, odometer, and parked / driving / charging worked out from those. This is the Ocean
  Live phone app's OBD code (`obd/`, each file names its source in `Fisker-Ocean-Apps` so they can be kept
  in sync), with the same sleep rules.
- Or the **Demo car** (sample data), the default until you choose.

**What doesn't**

- Anything that needs Nova's hardware: window, California Mode, tailgate, lock and climate
  controls are hidden (the Car screen says once, in small type, that they come with SuperNova), and so are
  the Status tab, the Nova/factory screen switch and the Nova-only settings.
- Values the OBD port doesn't give Ocean Live: tire pressures, locks, gear, outside temperature. They are
  left out, not guessed.
- Without a gear, the driving rules count the car as moving, so apps that need the driver's eyes (video)
  stay locked in Nova's app grid in OBD mode. Navigation and music apps open as usual.
- Only Bluetooth LE adapters (vLinker MC+, OBDLink CX and other BLE ELM327 adapters), as in Ocean Live.
  Classic-only (SPP) adapters are not supported.

**Read-only.** On this path Nova only reads. The transport refuses any command except ELM327 adapter
settings, choosing a module, the adapter's voltage reading and UDS ReadDataByIdentifier (`obd/ReadOnly.kt`,
tested in `ReadOnlyTest`). Ocean Live's fault clearing and module restarts were not ported. Nova sends
nothing to the car.

**Install**

1. Build or download the APK (`./gradlew assembleDebug`, `app/build/outputs/apk/debug`), copy it to the box
   (USB stick, or `adb install` if the box allows ADB) and install it. Allow installs from unknown sources
   if the box asks.
2. If the box lets you choose a home app (Android Settings, Apps, Default apps, Home app), choose Nova.
   Many AI boxes lock their own launcher. Then open Nova from the app list instead.
3. Open Nova, Settings, Car data and pick **OBD adapter**.

**Adapter pairing**

1. Plug the adapter into the Ocean's OBD port and switch the car on.
2. In Nova's Settings tap **Allow Bluetooth**. On Android 12 and newer this is the Nearby devices
   permission, and on Android 11 Location, which Android needs for Bluetooth searches. If you say no, Nova
   explains why and offers the app's Android settings. If Bluetooth is off it says so and offers Bluetooth
   settings.
3. Tap **Find adapters** and pick yours (adapters already paired with the box are listed too; OBD-looking
   names come first). Nova remembers it and reconnects when it comes on screen. A vLinker MC+ gets a new
   Bluetooth address each time it is plugged in. If it can't be found, Nova looks once for the same name
   and asks before using it.
4. vLinker adapters need firmware 2.2.82 or newer to wake up on their own in an electric car.

**Battery.** The Ocean Live sleep rules apply unchanged (`obd/SleepPolicy.kt`): reading stops after three
polls the car doesn't answer (it's asleep), after 10 minutes parked with Nova in the background, and after
a few failed reconnects. Nova never reconnects on a timer, only when it comes back on screen or you tap
Connect. An adapter left in the port still draws a little from the 12 V battery while the car is off, so
unplug it if the car will stand for a long time.

Not yet checked on a real AI box, a Pulse, or a real vLinker with this app. The OBD code is the code Ocean
Live uses on real Oceans, and the screens were checked as screenshots at the sizes above.

## In-car Help

Settings, Help (and saying "help" or "open help") opens the Nova guide inside Nova (`ui/HelpScreen.kt`): a
list of sections, topics in big text, and buttons that open the matching setting or tab ("Voice settings",
"Test microphone", "Check for updates now", "Profiles", "Map settings", "Charger key", "Open Navigate"...). The
search box shows only in Park, like every other place Nova takes typing; while driving only the section list
shows.

The text is `app/src/main/assets/help/nova_help.json`, made from the website's guide so there is one source of
truth. Don't edit the JSON; change the guide (`site/public/driftwood-guide.html` at the root of this repository) or
`tools/help/nova-help-extra.json` (fixes, more lines and sections for what the website doesn't cover: Navigate,
profiles, "Hey Nova", natural voice, the music pause, the new mic test), then run:

```sh
python3 tools/help/make_help.py            # reads ../site/public/driftwood-guide.html by default
```

The script stops if a fix in the extra file no longer matches the website, so a changed guide never ships a
stale fix. When the website catches up, move those parts into the guide and delete them from the extra file.
`HelpContentTest` checks the parse, the search, the buttons and that the bundled file covers the new features.

## Settings' start page

Settings opens on a list of categories (`ui/SettingsStart.kt`), each a picture and a name; Android's Back goes from a
page to the list, and from there out. `SettingsCategory` says which section is on which page. OV Oops has no start
page: the car's own nine names (`StockName`) stand beside the open page, the one used last. Settings has the map card's room there (`StockSizes.Slot.TALL`); a trip's next turn then stands over the car's
foot. A setting's control stands at the right of its name and line where it fits (a name alone needs only its own width), else under them (`Beside`, one rule for
every look). Developer tools is the last row while Developer options are on. **A new section goes into both tables**:
`SettingsStartTest` fails while one is on no page or on two.

## Search in Settings

The field at the top of every page of Settings and of Developer tools (`SettingsSearchField`) finds every section, row and switch, by its name, other
words for it ("dark", "blinker", "home and work") and the text under it (`ui/SettingsSearch.kt`; made by cariacou). Typing is for Park.
A result opens its place, scrolls to it and lights it up for a moment. A few things people look for in Settings stand on
another page (Home and Work, the sleep timer, your apps first, the cameras): their result opens that page. Home and Work is on
Navigate in the other looks and behind Home's "More" in OV Oops.

What it knows is written down in `ui/SettingsIndex.kt`, one line for each section and row, with what this car, screen and
build must have for it (`only`: the same question the page asks, `DrivingCameras.offeredHere` and the rest). **A new section or row needs
its line there.** `SettingsSearchTest` reads the settings' sources, once as every look draws them and once as OV Oops does, and
fails while one is missing, renamed, or says another line than the page. It runs in every build: what only the owner's
build has is asked for there and must not be found in the others.

OV Oops has other names and places: `oops` and `line` are a row's name and line there, `first` the option of a first view that
the row already is, `within` the option it stands in. `ui/StockFound.kt` has the first views' options themselves and works
out where each thing stands: on a first view, behind "More", or in the one list, each once. Where the same name is in two
places ("Natural voice", "Automatic heated seats"), the target says which one is meant (`SettingsFound.Target.option`), and
`tells` is the line that tells the second one apart. It has the search's own results too.

## Build and test

```sh
cd android
./gradlew testDebugUnitTest assembleDebug      # unit tests + the APK (app/build/outputs/apk/debug)
./gradlew :app:recordPaparazziDebug            # pictures of the screens, no emulator (app/src/test/snapshots)
```

`LinkTest` checks the Kotlin frames against frames made by the firmware's C library, byte for byte;
`CarTest` covers the signal decoder and the driving rules. `ObdTest`, `TrackerTest`, `SleepPolicyTest` and
`AdapterHelpTest` are Ocean Live's tests for the ported OBD code; `ReadOnlyTest` checks that the OBD path can't
write; `CarSourceTest` covers source selection, the top-bar labels and the OBD-to-screen mapping.
Driver display: the tests in [driver-display.md](driver-display.md), `TelltalesTest` (the safety floor), `EfficiencyTest`, `ReverseGateTest` (camera timing),
`ClusterNoVideoTest` (the no-video rule), `ClusterLinkTest` (heartbeat, display choice, navigation
notifications) and the `ClusterScreensTest` pictures; `./gradlew testDebugUnitTest verifyPaparazziDebug`
checks the pictures too.

## Signed releases (AI boxes and Pulse)

The public download is https://oceanlive.org/nova-launcher (the file itself is
`/downloads/nova/OceanLive-Nova.apk`). To publish a new version, bump `versionName` in
`android/app/build.gradle.kts`, push to main, then run **Actions → Nova app release → Run workflow**.
It runs no tests; it builds the release APK signed with the official Ocean Live upload key (the same key
as the phone app, so there is one key to keep safe), and uploads it to R2 with
`site/tools/downloads.mjs` from Fisker-Ocean-Apps. The site's Worker serves it from the `nova` channel.

One-time setup, in this repository's Settings → Secrets and variables → Actions (the same values as in
Fisker-Ocean-Apps): secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_STORE_PASSWORD`, `ANDROID_KEY_ALIAS`,
`ANDROID_KEY_PASSWORD`, `CLOUDFLARE_API_TOKEN`; variable `CLOUDFLARE_ACCOUNT_ID`. A wrong
key fails the build (`RELEASE_CERT` in `site/tools/downloads-lib.mjs`). Local signed builds read `android/keystore.properties`
(`storeFile`, `storePassword`, `keyAlias`, `keyPassword`; never committed).
