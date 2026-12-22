# Nova Light research build: mapping the car's CAN networks

The research build is a special firmware for **your own** Nova Light, in **your own** car. It records
what the car says on four of its CAN networks, so we can work out which message carries the gear, the
doors, the battery level, the speed and the steering-wheel buttons.

It only listens. The four CAN channels stay in listen-only mode, exactly as in the normal firmware:
the box never sends a frame, never acknowledges one, and the car cannot tell it is there. Never put
this build on a customer's board: it uploads raw car data and uses a lot of SIM data.

| Piece | Where |
| --- | --- |
| ID map, log filter, bit-rate detection | `fw/lib/lightres` (tests in `fw/tests/lightres`) |
| Upload, capture, the hooks into the Light | `fw/nrf/src_light/research.c`, `main_light.c` |
| The log on the 8 MB flash | `light/firmware/src/logic/ol_disclog.c`, `light/firmware/src/can_domain.c` |
| Build switch | `fw/nrf/light_research.conf` |
| Reading captures on the PC | `fw/tools/lightres.py` |

## 1. Build and flash it

On the Windows PC, set up as in [light-bringup.md](light-bringup.md) (sections 0 to 2). The research
build is the normal Light build plus one extra file:

```powershell
cd C:\ncs\v3.3.5
west build -p always -b nrf9151dk/nrf9151/ns -d C:\nova-build\light-research C:\nova\fw\nrf -- `
  '-DFILE_SUFFIX=light' '-DPM_STATIC_YML_FILE=pm_static_light.yml' '-DEXTRA_CONF_FILE=light_research.conf'

novaboot sign --key C:\nova-keys\owner.key --target nrf --version 0.1.0 C:\nova-build\light-research\merged.hex C:\nova-build\light-research-0.1.0.nova
```

Use the version in `C:\nova\fw\nrf\VERSION`. Flash it by cable, over the firmware that is on the board
(the bootloader, the 12 V calibration and the pairing are kept):

```powershell
probe-rs download --chip nRF9151_xxAA --binary-format bin --base-address 0x10000 C:\nova-build\light-research-0.1.0.nova
probe-rs reset --chip nRF9151_xxAA
```

Do **not** upload this file in /admin, Releases: a release goes to every Nova Light.

The other way round matters too. The research board still updates itself: if you publish a newer
normal Light release, the board installs it and the research build is gone. Flash it again by cable
when that happens.

**The dev channel.** There is now also a **dev** release channel in /admin, Releases (channel "dev
(dev-TX boxes only)"). A dev release goes only to boxes marked **dev TX**, and those boxes get only dev
releases, never normal ones. It belongs to the owner-only dev TX build, which can also transmit on CAN
channels 1-3 ([light-tx-dev.md](light-tx-dev.md)). That build is usually combined with this one
(`light_research.conf;light_tx.conf;...`). Once it is on the board, new builds come over LTE through the
dev channel instead of by cable. A research build without `light_tx.conf` still only listens. You can mark
its board dev TX anyway, just to get dev releases over LTE: that firmware ignores the commands.

To watch it: `probe-rs attach --chip nRF9151_xxAA C:\nova-build\light-research\nrf\zephyr\zephyr.elf`.
At start it logs `research build: ID map, log filter, bit rate detection`.

## 2. Mark the box as research in /admin

hardware.oceanlive.org/admin, the **Research** tab, **Mark a board as a research board**: paste the
board's ID (what `nova id` prints) and press **Mark as research**. The Boxes tab has the same button
on each Nova Light.

Only a board marked research gets the research part of a check-in answer (bit rates, the capture to
send), and the server refuses research uploads from any other board. A research build on a board
that is not marked still fills its own log, but nothing is kept and no capture starts.
**Stop research** on the board's card turns it off again; its captures stay until you delete them.

Marking and stopping only change what the server does. The board does not know: a research build
that is not marked, or that you stopped, still sends its ID map at every check-in while the car is
awake (up to 23 KB each time), the server answers "refused", and the SIM data is used all the same.
The only way to end that is to flash the normal firmware again (section 1, without the extra file).

## 3. What it does by itself

All of this happens only while the car is awake. When the car sleeps, the CAN side of the board is
switched off, as in the normal firmware.

* **ID map.** For every message ID on every channel it keeps: how many frames, the length, CAN or
  CAN FD, which of the first 8 bytes ever changed, and their smallest, largest and last value. It
  holds up to 640 IDs and starts again from zero when the box restarts. It is sent at every check-in
  while the car is awake, and the research build checks in **every 5 minutes** then (it does not slow
  down for the monthly data budget: see "The data budget" below). /admin keeps the
  newest one: **Show the ID map**, or **Download ID map** for the script.
* **Bit rates.** Each channel starts at 500 kbit/s (2 Mbit/s for CAN FD data). Every 5 seconds, a
  channel that sees errors and few or no good frames moves to the next rate in this list, still
  listen-only, until frames arrive cleanly:

  | Number | Nominal | CAN FD data |
  | --- | --- | --- |
  | 0 | 500 k | 2 M |
  | 1 | 500 k | 5 M |
  | 2 | 250 k | 2 M |
  | 3 | 1 M | 2 M |
  | 4 | 125 k | 1 M |
  | 5 | 500 k | 1 M |

  A silent network (no frames, no errors) keeps its rate. You can fix a channel's rate in /admin
  (pick it, **Save bit rates**); **Detect (try each rate)** lets the box search again. The rate a
  channel was on is reported with each capture.
* **Log.** Frames go into the 8 MB flash, oldest overwritten first. To make that last, a filter
  decides per ID: a frame whose data **changed** is kept at most once every 50 ms, and an
  **unchanged** frame once a second.
* **Data.** An ID map is up to 23 KB, so about 0.3 MB for each hour the car is awake. A capture is
  about 2.1 MB. The board's 1NCE SIM has 500 MB for its whole life: 50 captures would be about
  100 MB. Go back to the normal firmware when the mapping is done.

### The data budget

The normal Light keeps itself to 3 MB a month and slows its check-ins when it gets ahead of that. The
research build does **not** slow down: it checks in every 5 minutes while the car is awake however much
it has sent, because you chose to spend the data on captures. It still counts what it sends and reports
it at each check-in.

* The count is kept in its own record on the board. The normal firmware's monthly count is untouched,
  so going back to the normal firmware does not leave it throttled.
* The real limit is the SIM: 500 MB for its whole life. An ID map is about 0.3 MB for each hour the car
  is awake and a capture about 2.1 MB. Keep an eye on the SIM's balance in the 1NCE portal, and go back
  to the normal firmware when the mapping is done.

## 4. A capture, step by step

A capture is the **last 2 MB of the log** (512 sectors of 4 KB), frozen at the first check-in after
you ask for it.

1. Car switched on (awake). Start the thing you want to see: select the gear, open the door, drive.
2. /admin, Research, your board: press **Capture now**. The capture shows as "waiting for the
   board's next check-in".
3. **Keep doing it** until the capture shows "the board is still sending" (refresh the page). The
   board only hears about your click at its next check-in, up to 5 minutes later, and the capture is
   what came just before that
   moment ("log frozen" gives the time). The board's card says when it last checked in, so you can
   guess the next one.
4. Keep the car awake. The capture goes up in four parts of 512 KB, one per check-in: about
   15 minutes after it started. The bar shows the sectors received. While it is going up, nothing
   new is logged (the ID map carries on). If the car falls asleep, the upload carries on the next
   time it is awake. If the board restarts in between, it starts the capture again with whatever
   its log holds then.
5. When it shows "finished", **Download**. You get one `.nlc` file; rename it, here to `park.nlc`.
   A new log gives fewer than 512 sectors: the rest were never written.

Name the files after what you did: `park.nlc`, `reverse.nlc`, `door-open.nlc`, `soc78.nlc`.

### How many seconds a capture holds

Probably **tens of seconds, not minutes**. The arithmetic:

* A logged frame takes 16 bytes plus its data: 24 bytes for an 8-byte frame, 80 for a 64-byte CAN FD
  frame. 2 MB holds about 87,000 8-byte frames.
* The filter keeps up to 20 frames a second for each ID whose data keeps changing, and 1 a second
  for an ID that stays the same. A message with a rolling counter or a checksum changes every time.
* So, with 8-byte frames: **seconds = about 4,350 / (the number of IDs that keep changing)**.
  100 such IDs give about 43 s, 200 give about 22 s, and the most the ID map can hold (640) about
  7 s. Long CAN FD frames make it shorter still. A test on the PC with 280 made-up changing IDs
  held 15.9 s.

How many of the Ocean's IDs change that fast is not known. **On the first capture, read "time span"
in `lightres.py info`** and plan everything else around that number. If it is too short to work
with, the fix is in the firmware's filter (`LR_CHANGED_GAP_MS` in `fw/lib/lightres`, or not counting
a counter-only change as a change).

Because the window is short and you cannot pick its moment, a capture can show two kinds of thing:

* something that **stays the same** the whole time you wait (a gear, an open door, a steady speed);
* something you **repeat without stopping**, with one round shorter than the window (a button pressed
  once a second).

A one-off event (pulling away once, one door opening) will almost always fall outside the window.

## 5. Reading a capture on the Mac

`fw/tools/lightres.py` needs Python 3 and nothing else.

```sh
python3 fw/tools/lightres.py info park.nlc              # time span, frames and IDs per channel, bit rates
python3 fw/tools/lightres.py ids park.nlc --changed     # the ID map, only IDs whose data moved
python3 fw/tools/lightres.py ids idmap.nlr              # the same from an ID map downloaded from /admin
python3 fw/tools/lightres.py dump park.nlc --ch 3 --id 0x3C0
python3 fw/tools/lightres.py changes park.nlc --ch 3 --id 0x3C0
python3 fw/tools/lightres.py diff park.nlc reverse.nlc
python3 fw/tools/lightres.py find soc78.nlc --value 78
python3 fw/tools/lightres.py csv park.nlc -o park.csv
python3 fw/tools/lightres.py candump park.nlc -o park.log               # can-utils
python3 fw/tools/lightres.py candump park.nlc --savvy -o park-savvy.log  # SavvyCAN, every byte
python3 fw/tools/lightres.py savvycan park.nlc -o park-gvret.csv         # SavvyCAN, first 8 bytes
python3 fw/tools/lightres.py selftest
```

Every command takes `--ch 1..4` and `--id 0x...`. Channels as wired by the harness
([light-bringup.md](light-bringup.md)): 1 = EV, 2 = Thermal, 3 = Body, 4 = Inverter.

* **changes** takes one ID and says, for each byte: always the same, a few values (a switch or a
  state), a range (a measured value), or busy (a counter or checksum). It lists which bits flipped
  and how often, then a time line with the changed bytes marked `*`.
* **diff** compares two captures. First the bytes that had one value in A and another in B, then
  bytes that took different values, then IDs that are in only one of them.
* **find** looks for a number you read off the dashboard, in every byte and every pair of bytes (both
  byte orders), as `value = raw x scale`. Without `--scale` it tries 1, 0.5, 0.4, 0.25, 0.1, 0.01
  and 0.001. `--also other.nlc 64` keeps only the places that also read 64 in the other capture.
* **candump** writes the can-utils log format with `can1` to `can4` (`123#DATA`, and `123##`
  for CAN FD), for `canplayer` and other can-utils tools. `--plain` writes CAN FD frames as
  `123#DATA` too, for tools that do not know `##`.
* **For SavvyCAN** there are two files. In both cases choose the file type yourself in File, Load
  Log File; do not leave it on "Autodetect File Type", which can refuse a good file.
  * `candump --savvy`: file type **"Candump/Kayak"**. Lines look like
    `(time) can1 334 [24] D8 8A ...`. This is the one to use: SavvyCAN reads every byte of a CAN FD
    frame from it, and frames with no data. It cannot mark a remote frame (written as a frame with
    no data) and SavvyCAN shows an extended ID of 7FF or less as a standard one; the script warns
    when a capture has either.
  * `savvycan`: file type **"GVRET Logs"**, SavvyCAN's own CSV. It holds only 8 bytes per frame: a
    longer CAN FD frame is cut to its first 8, and the script says how many were cut.

  Do not load the plain `candump` file in SavvyCAN: it skips frames with no data and reads the wrong
  ID from `##` lines.

Times: inside one channel, the gaps between frames are exact (microseconds, from the CAN chip).
Between channels they can be up to half a second apart, because the log stores the box's clock only
in whole seconds.

## 6. Recipes

Change **one thing** between two captures and keep everything else the same: same place, doors shut,
climate left alone. Then anything in `diff` is likely your signal. Do it twice if you can: a real
signal shows up both times.

Two things to keep in mind (section 4): a capture probably holds only tens of seconds, at a moment
you cannot pick, so every recipe below either holds one state or repeats one action without a
break. Between captures, the ID map, which comes up at every check-in, is a quick first look:
`ids idmap.nlr --changed` shows which bytes moved since the box started, and their smallest and
largest value.

**Gear.** Car on, foot on the brake, standing still. Select P, press Capture now, stay in P until the
capture has started. The same for R, N and D.

```sh
python3 fw/tools/lightres.py diff park.nlc reverse.nlc
python3 fw/tools/lightres.py diff park.nlc drive.nlc
```

Look for a byte that is "always" one value in each file and has four different values over the four
files. Check it with `dump --ch C --id 0x...` on each file.

Quicker but rougher, and only if one whole round fits in the window: one capture while you go P, R,
N, D again and again without a break, then `ids --changed` and `changes` on the candidates: the gear
byte steps through four values in the same order each round. At 5 seconds a gear a round is 20
seconds, which the capture may not hold. Read "time span" on an earlier capture first; if it is
under about 30 seconds, use the four separate captures.

**Doors.** One capture with every door shut, one with the driver's door open the whole time, then
`diff`. Repeat per door, the tailgate and the bonnet. Expect one bit per door, often all in one ID on
the Body channel.

**Speed.** With a passenger doing the clicking, never the driver: hold a steady speed (cruise control,
say 50 km/h) until the capture has started.

```sh
python3 fw/tools/lightres.py find speed50.nlc --value 50 --tol 1
python3 fw/tools/lightres.py find speed50.nlc --value 50 --tol 1 --also speed80.nlc 80
```

A third capture standing still (`--also stop.nlc 0`) narrows it further. Wheel speeds look the same
four times over in one ID.

To see the value climb smoothly from 0 you would need a capture of pulling away, and a single
pull-away will almost never land inside the window. Only somewhere safe and empty: pull away to
walking pace and stop, over and over, until the capture has started; then `changes` on the
candidates. Otherwise leave it: three steady speeds that all fit are proof enough.

**Battery %.** Note the percentage on the dashboard when you press Capture now.

```sh
python3 fw/tools/lightres.py find soc78.nlc --value 78
python3 fw/tools/lightres.py find soc78.nlc --value 78 --also soc64.nlc 64
```

One capture gives many false hits (any byte that happens to hold 78). A second one at another
percentage usually leaves a handful. The car may also carry a second, unrounded value for the pack
itself that differs from the dashboard by a few percent: try `--tol 3`.

**Steering-wheel buttons.** Car on, parked. Press Capture now, then press **one** button once a
second until the capture has started. Make a second capture touching nothing.

```sh
python3 fw/tools/lightres.py diff idle.nlc volume-up.nlc
python3 fw/tools/lightres.py changes volume-up.nlc --ch 3 --id 0x...
```

In `changes` the button is a bit that flipped about twice per press. The buttons may travel on a LIN
wire to a module that puts them on CAN; if nothing shows on these four networks, they are on one of
the other eight.

**12 V.** The box measures the 12 V itself, and /admin shows it. Read it at the capture and search:

```sh
python3 fw/tools/lightres.py find drive.nlc --value 14.2 --tol 0.2
```

A second capture with the car just woken and not yet charging (about 12.6 V) with `--also` narrows it.

**Driver-assist data (lane lines, cars ahead).** The camera behind the windshield normally works out
the lane lines and the vehicles ahead by itself and sends only those results onto a CAN network. This
recipe looks for them. It is for finding out what the car reports; the box only listens.

*Read this first:* the driver-assist network is probably **not** one of the four the harness reaches
(section 8, "Four networks of twelve"). Run the recipe on the four you have first: values are often
repeated on the body or EV network for the instrument cluster (the lane and car pictures it draws).
If nothing turns up, one harness channel has to be moved to the driver-assist network at the spider
port, and its pins are not known yet.

*Safety:* a passenger does all the clicking, never the driver. Drive normally, on roads where what is
asked below is ordinary driving. Do not weave or tailgate to get a capture.

Captures to make (each is a state held steady until the capture has started, section 4):

| File | What to hold |
| --- | --- |
| `nolines.nlc` | A road or empty car park with **no** lane markings, steady speed |
| `lines-centre.nlc` | Clear lane markings both sides, steady speed, centred in the lane |
| `lines-left.nlc` | Same road and speed, keeping to the **left** side of the lane |
| `lines-right.nlc` | Same road and speed, keeping to the **right** side of the lane |
| `nolead.nlc` | Clear lane, nothing ahead for a long way |
| `lead-far.nlc` | Following a car at a long, steady distance (say 60 m) |
| `lead-near.nlc` | Following the same car at a normal, steady distance (say 25 m) |
| `acc-on.nlc` | Adaptive cruise switched on and holding speed |
| `acc-off.nlc` | Same road and speed, cruise off |

Note the speed for every capture, and for the lead captures your best guess of the distance.

```sh
python3 fw/tools/lightres.py info lines-centre.nlc                 # time span: how long each capture really holds
python3 fw/tools/lightres.py diff nolines.nlc lines-centre.nlc     # "lines seen" flags, line type and quality
python3 fw/tools/lightres.py diff lines-left.nlc lines-right.nlc   # distance to the left and right line
python3 fw/tools/lightres.py diff nolead.nlc lead-near.nlc         # "vehicle ahead" flag, distance, closing speed
python3 fw/tools/lightres.py diff lead-far.nlc lead-near.nlc
python3 fw/tools/lightres.py diff acc-off.nlc acc-on.nlc           # cruise state, set speed
python3 fw/tools/lightres.py find lead-near.nlc --value 25 --tol 8 --also lead-far.nlc 60
```

What to look for:

* **Lines seen.** A bit or small number that is one value in `nolines` and another in all three
  `lines-*` files. Often one for the left line and one for the right.
* **Position in the lane.** Two values that move in opposite directions between `lines-left` and
  `lines-right`: the distance to the left line shrinks as the distance to the right line grows. They
  are often signed, in centimetres or 1/256 m, and sit next to the "lines seen" bits in the same ID.
  `changes` on a candidate should show a value that wanders slowly, not one that jumps.
* **Vehicle ahead.** A flag that differs between `nolead` and the lead files, with a distance beside
  it that is smaller in `lead-near` than in `lead-far`. Radar and camera each may report one.
* **Cruise.** The set speed is a number equal to what the dashboard shows; `find --value` with it.
* **Steering.** While you are here: the steering angle is near 0 in `lines-centre` and steady, and it
  is worth one capture on a long, steady bend (`bend-left.nlc`) to find it and the steering torque.

Limits of this recipe:

* A capture holds tens of seconds and you cannot pick its moment (section 4), so only steady states
  work. A lane change or a car cutting in will almost never land in the window.
* Counters and checksums change in every frame and will show up in every `diff`. A byte that takes
  all 16 or 256 values in order is a counter, not a measurement.
* Finding these messages shows what the car **reports**. It says nothing about whether the car's
  steering or brakes accept commands from outside, and the Light cannot test that: it has no way to
  transmit on these networks.

## 7. Using what you found

Write down for each signal: channel, ID, standard or extended, first bit, length, byte order, scale,
offset, unit, and the captures that prove it.

**Nova app** (`android/app/src/main/java/org/oceanlive/nova/car/Signals.kt`). Add a `Signal` to
`Signals.ocean` with one of the `CarKeys` names; the home and car screens then show it.

```kotlin
val ocean: List<Signal> = listOf(
    // two bytes, bytes 4-5, high byte first, 0.1 % a step: startBit is the top bit of byte 4
    Signal(CarKeys.SOC, bus = 1, id = 0x2A0, startBit = 39, length = 16, littleEndian = false, scale = 0.1, unit = "%"),
    // one bit: bit 3 of byte 0
    Signal(CarKeys.LOCKED, bus = 3, id = 0x3C0, startBit = 3, length = 1),
)
```

The IDs here are made up. `startBit` counts as in a DBC file: byte number
x 8 + bit number. For "low byte first" it is the lowest bit of the first byte. For "high byte first"
(`littleEndian = false`) it is the highest bit of the first byte. `CarKeys` has `SOC`, `RANGE_KM`,
`CHARGING`, `HV_TEMP`, `TIRE_FL` / `FR` / `RL` / `RR`, `LOCKED` and `OUTSIDE_C`; add a name there for
anything new. `bus` is the SuperNova supervisor's bus number, counted from 0 (its connector CAN1 is
bus 0, CAN4 is bus 3), which is not the Light's channel number: check the wiring before copying it.

**Supervisor gear frame** ([software.md](software.md), open question 1; code in
`fw/app/supervisor/src/gear.c`, settings in `fw/app/supervisor/Kconfig`). Put these in the
supervisor's `prj.conf`:

```
CONFIG_NOVA_GEAR_BUS=3        # CAN1-CAN4 = 1-4 (here not from 0); 0 = not set, the supervisor then always shows the factory picture
CONFIG_NOVA_GEAR_ID=0x3C0
CONFIG_NOVA_GEAR_BYTE=1
CONFIG_NOVA_GEAR_MASK=0x0f
CONFIG_NOVA_GEAR_VAL_P=0x1
CONFIG_NOVA_GEAR_VAL_R=0x2
CONFIG_NOVA_GEAR_VAL_N=0x3
CONFIG_NOVA_GEAR_VAL_D=0x4
```

The numbers above are made up. The gear frame decides when the car's own reversing picture is shown,
so set it only from captures that agree twice, and test reverse on the car before trusting it. Then
tick open question 1 in software.md.

## 8. Limits

* **Listen-only.** It cannot ask the car anything. Values the car only gives on request (UDS, as the
  phone app uses over OBD) never show up.
* **Four networks of twelve.** The harness reaches EV, Thermal, Body and Inverter. A signal on another
  spider-port network needs the harness moved.
* **The filter.** Per ID, a changed frame is logged at most every 50 ms and an unchanged one once a
  second. So the log cannot show how often the car really sends a message, counters skip values, and
  an event shorter than 50 ms can be missed. The ID map counts every frame.
* **8 MB, and 2 MB per capture.** The log is a loop; a capture is its newest 2 MB: about 87,000
  8-byte frames, which is roughly 4,350 seconds divided by the number of IDs that keep changing.
  Expect tens of seconds, not minutes (section 4).
* **The capture moment.** The log freezes at a check-in, up to 5 minutes after your click. You cannot
  pick the second, so a one-off event is almost always missed.
* **Data.** The research build does not pace itself: every capture is about 2.1 MB of the SIM's
  500 MB lifetime allowance (section 3).
* **Stopping.** The board keeps sending ID maps, and using SIM data, until the normal firmware is
  flashed again (section 2).
* **The ID map** covers the first 8 bytes of each message and 640 IDs. Frames of later IDs are counted
  as "dropped" and are not logged.
* **Clock.** Between channels, times can be half a second apart (section 5).
* **No checksum in the log.** A sector has a header check only. The script skips sectors with a bad
  header and stops reading a sector at a record that makes no sense, with a warning.
* **Only awake.** Nothing is recorded while the car sleeps, so the wake-up itself is missed up to the
  moment the box sees the 12 V rise and switches its CAN side on.

## 9. Not checked yet

Nothing below has been tried on the car or on a real board.

* [ ] The research build running on a real board. Only its libraries are tested, on the PC.
* [ ] The spider-port pinout, and that channels 1-4 really are EV, Thermal, Body and Inverter.
* [ ] The Ocean's bit rates, and that the six rates in the list cover them (CAN FD data at 4 M is
      not in the list).
* [ ] The research build's check-ins really stay at 5 minutes after several captures (its own data
      count, no pacing: `main_light.c`), and the normal firmware's count is untouched afterwards.
* [ ] How long 2 MB of log lasts on the real car (section 4 has the arithmetic; the number of
      fast-changing IDs is the unknown).
* [ ] The upload over LTE end to end: ID map, capture parts, resume after sleep, the real data use.
* [ ] /admin's Research tab used with a real board. The button names here were read from the page's
      code, and the script has not read a file that the server really made.
* [ ] `lightres.py` on a capture from the car. Its self-test reads sectors written by the firmware's
      own code on the PC, with made-up frames.
* [ ] Time stamps from the real CAN chips (one counter per chip; the script assumes microseconds and
      that a chip's counter restarts when its channel does).
* [ ] The candump and SavvyCAN files opened in can-utils and SavvyCAN. The formats, and what
      SavvyCAN's file check accepts, were read from their source code (can-utils `lib.c`, SavvyCAN
      `framefileio.cpp`), not tried in the programs.
* [ ] That a newer normal release replaces the research build as section 1 says, and what happens to
      a capture that is half sent at that moment.
* [ ] Any signal at all. The recipes are the usual method; the Ocean may pack things differently
      (several signals in one byte, values that are not byte-aligned, which `find` does not search).
