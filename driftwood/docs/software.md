# Nova software

Status (Nov 2026): **supervisor and card firmware build for the real boards; the core logic is unit tested
(131 tests in 11 suites). The card holds the display wake line (cable #28) at 12 V while Nova has the screen, and watches what the ICC does on it (tap discovery, below).** The Nova app's first version builds and is tested (docs/nova-app.md). Not yet: touch
decoding + USB HID on the card (waits for the tap result), the nRF9151 link.

Build (from the folder that holds the Driftwood checkout, Zephyr SDK or arm-none-eabi-gcc installed):

```sh
west init -l --mf driftwood/fw/west.yml Driftwood && west update
west build -b nova_core Driftwood/driftwood/fw/boot          # bootloaders (once each, with the ST-Link)
west build -b nova_card Driftwood/driftwood/fw/boot
west build -b nova_core Driftwood/driftwood/fw/app/supervisor
west build -b nova_card Driftwood/driftwood/fw/app/card
zephyr/scripts/twister -T Driftwood/driftwood/fw/tests -p native_sim/native/64   # unit tests on the PC
python3 Driftwood/driftwood/fw/tools/novamon.py --selftest                       # Nova link monitor
```

## Pieces

| Piece | Runs on | Language / base | Job |
| --- | --- | --- | --- |
| **Supervisor firmware** (`fw/app/supervisor`) | STM32G0B1 on the Nova Core | C, Zephyr | Power, the four listen-only CAN channels (the Nova Light's MCP2518FD driver), the safety rules, the video select lines, the CAN transmit gate (SuperNova), link to the compute module |
| **Card firmware** (`fw/app/card`) | STM32G0B1 on the video card | C, Zephyr | Sets up the DS90UB948 / DS90UB941AS from the DIP switch, reports link state, holds the display wake line (cable #28) at 12 V while Nova has the screen, watches that line (tap discovery) and, later, sends touches to the compute module as USB HID |
| **Nova app** (`android/`, [nova-app.md](nova-app.md)) | SMARC module (RK3568, Android) | Kotlin, Compose | The Nova screen: dashboard, apps, status, settings; talks to the supervisor over the Nova link. Android only: no CarPlay / Android Auto |
| **nRF9151 firmware** (`fw/nrf`, [nrf.md](nrf.md)) | nRF9151 | C, nRF Connect SDK (Zephyr) | SuperNova build: LTE-M, GNSS, check-ins, remote commands. Light build (the Nova Light board): 12 V, listen-only CAN, 1NCE check-ins |

Both MCUs run Zephyr because it already has drivers for the parts on the boards (STM32 FDCAN, USB device HID,
I2C target, STM32G0 ADC/UART; the MCP2518FDs use the Light's own listen-only driver, because Zephyr's needs a
level interrupt that the STM32G0 doesn't have and starts before the CAN supply is on) and because the nRF9151 (Light, SuperNova) is Zephyr-based too.

**Rule:** anything that decides what the driver sees (which picture is on screen, reverse camera, power) lives
in the supervisor and must work while Android is booting, updating or hung. Android asks; the supervisor decides.

## Code layout

```
fw/
  west.yml                 Zephyr version and modules (STM32 HAL, CMSIS only)
  boards/oceanlive/        board definitions: nova_core (supervisor), nova_card (video card MCU)
  lib/novalink/            Nova link framing and messages (COBS + CRC-16), shared by both MCUs and the app
  lib/safety/              video-select rules: reverse, heartbeat, takeover permission (pure C)
  lib/power/               supervisor power state machine (pure C)
  lib/novaboot/            signed images, developer certificates, update protocol (pure C, tested)
  lib/monocypher/          Monocypher 4.0.3, third party (BSD-2 / CC0): EdDSA + BLAKE2b
  boot/                    bootloader for the supervisor and the video card (docs/updates.md)
  lib/tapscan/             tap discovery: classify a wire from its edge timing, pick the CAN bit rate (pure C)
  lib/wake/                display wake line (cable #28): when the card holds it at 12 V (pure C, tested)
  lib/takeover/            when the card may take the display over: CARD_READY (pure C, tested)
  app/supervisor/          Zephyr application for the Nova Core MCU
  app/card/                Zephyr application for the video card MCU
  tests/                   ztest suites, run on the PC (native_sim) and in CI
  tools/novaboot.py        sign images, issue developer certificates, update a box (docs/updates.md)
  tools/novamon.py         Nova link monitor (tap result and live tap data), Python 3, no dependencies
```

The pure-C libraries take no Zephyr calls: inputs are plain structs and times, outputs are decisions. The
Zephyr apps only move data between hardware and these libraries. That is what makes the rules testable on a PC.

## Safety rules (lib/safety)

From design doc 4.3. Evaluated every 10 ms and on every relevant CAN frame.

| Input | Output |
| --- | --- |
| Gear = Reverse (CAN) | VID_SEL low (factory picture) at once. Target < 100 ms from the CAN frame. Held for 2 s after leaving reverse |
| No valid gear frame for 500 ms while the car is awake (a value the firmware can't read counts as none) | Treated as Reverse (fail to the factory picture) |
| No heartbeat from the compute module for 500 ms | VID_SEL low |
| Compute module asks for the factory picture, or has not asked for Nova | VID_SEL low |
| Card not ready (I2C status), or not answering for 350 ms | VID_SEL low |
| Takeover started, but the card doesn't report the display link within 0.8 s, or the link is lost later | VID_SEL low, next try after 5 s |
| DIP 4 on the card (takeover off) | VID_SEL low, permanently |
| Everything else, and the compute module asks for Nova | VID_SEL high |

VID_ACTIVE (card power / video path allowed) follows the power state: high only in RUN.
The card's AND gate needs VID_ACTIVE, VID_SEL and its own CARD_READY, so either MCU can always force the
factory picture on its own.

## Taking the display over (lib/takeover)

The relays connect the display either to the ICC or to the card's DS90UB941AS, so the card can only see the
display once they are on. CARD_READY therefore says "my side is good", and the display is checked right
after. Evaluated every 20 ms by the card.

| Input | CARD_READY |
| --- | --- |
| Both FPD-Link chips set up, DIP 4 off, DSI pixel clock present | High |
| Set-up failed or lost, a new set-up asked for, DIP 4 on (read all the time) | Low at once. If the display was on the card: tried again after a pause |
| Relays on, but no display link within 0.5 s | Low, tried again after a pause |
| Display link or pixel clock gone for 3 readings (60 ms) | Low, tried again after a pause |

The pause is 3 s, then 6, 12, ... up to 60 s; 3 s again once a display link has held for 10 s. One or two bad
readings of the display link never reach the supervisor: the card's STATUS keeps saying it is locked until
CARD_READY goes low.

A set-up that fails (a chip doesn't answer, or its I2C bus is held low) is tried again after 0.5 s, 1 s, ... 10 s,
and the card notices a chip that lost its set-up (a dip of its supply).

## Display wake line (lib/wake)

Cable #28 keeps the centre screen awake while it is at 12 V (design doc 4.4). The card holds it at 12 V
while Nova has the screen. On the board the 12 V needs the relay signal AND the MCU's WAKE_EN (PB6), so
the rules below can only narrow what the hardware allows. Evaluated every 20 ms by the card.

| Input | WAKE_EN |
| --- | --- |
| CARD_READY given AND VID_SEL high AND VID_ACTIVE high (the relays are on) | High: 12 V on cable #28 |
| Any of the three low: factory picture, reverse gear, supervisor not in RUN, card set-up failed, display link or pixel clock lost, DIP 4 | Low, in the same step. WAKE_EN is written before CARD_READY, so the 12 V is gone before the relays can release |
| On, but the line reads low for 300 ms (short to ground, or something pulls it down) | Low for 2 s, then tried again. Reported as a fault until the line reads high |
| On, but the read-back gives no reading (ADC not up, conversion failed) | Stays high: no reading is not a short, and the switch on the Nova Core limits the current by itself. Reported as driven, not high, no fault. The 300 ms count starts again when readings come back |
| MCU in reset, bootloader, watchdog reset | Low (pin not driven, 100k pull-down) |

Read-back: the same wire comes back through 100k and a clamp to the ADC (TAP_A), with 1 nF at the pin. 5 V
and 12 V both read as full scale; "high" is 3.0 V or more at the pin. A wire nobody drives reads near 0 V:
the card puts no voltage on it (the CAN receiver, which rests at 2.5 V, is on J4 pins 2 and 3, not on
the wake wire) and takes 85 uA from it at 12 V. "Driven, not high, no fault" for more than 0.3 s means the
read-back itself is not working. Unverified: the load on the line, and whether the ICC pulls it low
actively; both are on the bench checklist in design doc 4.4.

## Power (lib/power)

```
 SLEEP --(switched 12 V, or CAN activity)--> BOOT --(SMARC heartbeat)--> RUN
   ^                                           |                          |
   |                                           +--(no heartbeat 90 s)--> reset the SMARC, up to 3 times
   +--(25 s after its answer, or 30 s without one)-- SHUTDOWN <--(switched 12 V off and no CAN for 10 s)--+
```

* SLEEP: 5 V off (SUP_5V_OFF high), 3V3M off, CAN transceivers powered (listen for wake) only on SuperNova;
  on Flare/Quasar the supervisor wakes on switched 12 V. The firmware tells them apart by the KL30 divider,
  which only SuperNova has. Target < 0.1 mA (Flare/Quasar). **Not reached yet:** the supervisor itself only idles,
  it doesn't stop its clocks. SuperNova's nRF9151 still gets the 12 V and the state once a minute.
* BOOT: 5 V on, 3V3M on, card out of reset, SMARC power button pulse; wait for the first heartbeat.
* RUN: everything on; VID_ACTIVE high.
* SHUTDOWN: tell the SMARC to shut down (message + SMARC_SLEEP_N). Its acknowledgement means "shutting down now",
  not "off": the rails go off 25 s after it (the seconds named in SHUTDOWN_REQ; Android needs them to unmount), or
  after 30 s without an answer. So the app sends it only once Android has begun to shut down (ACTION_SHUTDOWN); if
  switched 12 V comes back before that, the supervisor returns to RUN. The rails then stay off for at least 2 s, so the
  module really restarts.
* A supervisor that restarts (watchdog, firmware update) with the rails on leaves them on and waits for the
  module's heartbeat, without pressing its power button.

## Nova link: supervisor <-> compute module (lib/novalink)

UART at 921600 baud, 8N1 (supervisor USART1 PB6/PB7, SMARC SER0). Every frame:

```
COBS( type:u8 | seq:u8 | len:u16 LE | payload[len] | crc16:u16 LE ) 0x00
```

CRC-16/CCITT-FALSE (poly 0x1021, init 0xFFFF) over type..payload. `seq` counts per sender. Unknown types are
ignored, so either side can be newer. Max payload 512 bytes.

| Type | Dir | Name | Payload |
| --- | --- | --- | --- |
| 0x01 | both | HELLO | protocol version u16, firmware version string |
| 0x02 | SMARC->sup | HEARTBEAT | uptime ms u32, wants_nova u8 (1 = show Nova), app state u8 |
| 0x03 | sup->SMARC | STATUS | power state u8, vid_sel u8, reason u8 (why the factory picture), 12 V mV u16, card flags u8 (the card's STATUS register, below), CAN controllers listening u8 (bit n = bus n; a missing bit = that controller didn't start or failed, it is tried again) |
| 0x10 | sup->SMARC | CAN_FRAMES | count u8, then per frame: bus u8, flags u8 (bit0 extended, bit1 FD, bit2 BRS, bit3 serial bytes), id u32, ts_ms u32, dlc u8, data[len(dlc)]. Bus 0-3 = the car buses; 4 = tap CAN frames; 5 = tap serial bytes (id = tap line, dlc = byte count) |
| 0x11 | SMARC->sup | CAN_FILTER | bus u8 (0-3, as in CAN_FRAMES), count u8, then id u32 / mask u32 pairs (frames forwarded to the SMARC) |
| 0x20 | sup->SMARC | VEHICLE | gear u8 (P/R/N/D/unknown), speed 0.01 km/h u16 (always 0 so far: the frame isn't identified, and the app shows no speed rather than that, `Vehicle.SPEED_SENT`), ignition u8. Every 100 ms; the app forgets the gear after a second without one |
| 0x21 | sup->SMARC | CARD | flags u8 (the card's STATUS register: ready, des lock, ser lock, relays, DIP off, and bits 5-7 the wake line: driven, reads high, fault), dip u8, ICC pixel clock kHz u32, ICC link mode u8, fault u8 (the card's FAULT register) |
| 0x22 | sup->SMARC | TAP | tap discovery result, 27 bytes (`struct nl_tap`): state, kind, line, flags (bit4 live data was lost since the last result, bit5 a CAN bit rate could not be set), rate u32, resting mV u16 x3, confidence, kind per line x3, CAN FD data rate u32, count u32, PWM duty. Every 500 ms once discovery has started |
| 0x23 | SMARC->sup | TAP_CTL | u8: bit0 run discovery again, bit1 stream every tap frame (default: only frames whose data changed) |
| 0x30 | sup->SMARC | SHUTDOWN_REQ | reason u8, seconds from the acknowledgement until power off u8 (25) |
| 0x31 | SMARC->sup | SHUTDOWN_ACK | (empty) |
| 0x50-0x59 | both | BOOT_ENTER, BL_* | firmware update, developer certificates, lease tokens ([updates.md](updates.md)) |
| 0x5A / 0x5B | both | CARD_BL / CARD_BL_REPLY | the same, for the video card's bootloader, relayed by the supervisor |
| 0x28 | SMARC->sup | CLUSTER_HEARTBEAT | SuperNova driver display: uptime ms u32, alive u8 (1 = the cluster UI drew a frame in the last 400 ms). Every 100 ms while Nova wants the driver display. **App side only; firmware TODO:** keep the second card's relays on Nova only while alive = 1 arrives every 500 ms ([nova-app.md](nova-app.md), "Driver display") |
| 0x40 | nRF->sup | TX_REQ | SuperNova only: a remote command the nRF9151 has checked: action u8, arg u16; refused unless the transmit gate rules allow it |
| 0x41 | sup->nRF | TX_RESULT | action u8, result u8 (`enum nl_tx_result`); the nRF9151 reports 6 "no answer" when it gets none |

## Card link: supervisor <-> video card (I2C)

Card MCU = I2C target at 0x40 on the Nova Core card bus (supervisor I2C2, 400 kHz, 4.7k pull-ups).
Register map (8-bit registers, multi-byte little-endian, 256 registers):

| Reg | Name | R/W | Meaning |
| --- | --- | --- | --- |
| 0x00 | ID | R | 0x4E ('N') |
| 0x01 | VERSION | R | firmware version |
| 0x02 | STATUS | R | bit0 ready, bit1 DS90UB948 locked (ICC link), bit2 DS90UB941AS locked (display link), bit3 relays on, bit4 takeover disabled by DIP, bit5 the card drives 12 V on the wake line (cable #28), bit6 the wake line reads high, bit7 wake fault (driven but the line stays low) |
| 0x03 | DIP | R | DIP switch, bit n = switch n+1 on |
| 0x04-0x07 | ICC_PCLK | R | ICC pixel clock from the DS90UB948 FREQUENCY_COUNTER; raw count until calibrated against a known clock on the bench **[verify]** |
| 0x08 | ICC_MODE | R | 0 none, 1 single link, 2 dual link |
| 0x09 | DSP_MODE | R | display link: 0 none, 1 single, 2 dual, 3 backward compatible (UB926/928) |
| 0x0A-0x0B | DSI_CLK_MHZ | R/W (written by the supervisor when the compute module runs, `CONFIG_NOVA_DSI_CLK_MHZ`) | the SMARC's DSI clock in MHz (default 446 = 1080p60, 24 bpp, 4 lanes); sets the DS90UB941AS skip timing. A card that restarted on its own says the default again: the supervisor then sets it up again |
| 0x0C | FAULT | R | bit0 serdes set-up failed or lost (tried again), bit1 the serdes I2C bus is held low. Sent on in the CARD message; `fw/tools/novamon.py` shows it |
| 0x10 | CONTROL | W | bit0 run the serdes set-up again (the supervisor sends it when the compute module starts to run; needed again when its DSI output changes) |
| 0x20-0x3A | TAP | R | tap discovery result, same 27 bytes as the TAP message |
| 0x3C | TAP_CONTROL | W | bit0 run discovery again, bit1 stream every frame, bit2 page taken (the card loads the next page) |
| 0x3D | TAP_PAGE_LEN | R | bytes in the tap page, 0 = empty |
| 0x40-0xFF | TAP_PAGE | R | up to 192 bytes of live tap data, already in the CAN_FRAMES payload format |

The supervisor (in RUN) checks TAP_PAGE_LEN every 20 ms; when it is not 0 it reads the page, writes
TAPC page-taken, and sends the page unchanged as CAN_FRAMES. It sends TAP every 500 ms.

CARD_INT_N goes low when STATUS changes and is released when the supervisor reads STATUS.
CARD_READY (to the relay AND gate): "Taking the display over", above.

## Tap discovery (cable #28)

Goal: see what cable #28 does without a meter or scope, using only the video card.
(2026-11-29: #28 is **not** touch. Touch rides the HSD video link. #28 is the display's wake line: 12 V
keeps the screen awake. See docs/nova-design.md 4.4. Tap discovery now shows what the ICC does on that
line, and can look at two more wires.)

**Splice.** J4 (JST GH 4-pin) with a two-wire splice lead, like the Pulse: the wake wire and its ground.
Nothing is cut. Pin 1 is an input and an output: the card listens to the wire all the time and, only
while Nova has the screen, adds 12 V to it through a diode (it never pulls the wire down). Pins 2 and 3
only listen. Each input goes through a resistor with clamp diodes (pin 1: 100k and 1 nF, so the wake wire
is barely loaded; pins 2 and 3: 10k). A listen-only CAN receiver sits across pins 2 and 3 (its transmit pin
is tied off on the board); it holds those two pins near 2.5 V while they are open. Any level from 0 to
12 V is safe on every pin.

| J4 | Connect to |
| --- | --- |
| 1 TAP_A / wake | cable #28, the display wake line. Listen-only input, plus Nova's switched 12 V (145 mA limit) while Nova has the screen |
| 2 TAP_B | spare listen-only input, and CAN-H of the listen-only CAN receiver. Leave open (or any other wire you want looked at) |
| 3 TAP_C | spare listen-only input, and CAN-L. Leave open |
| 4 GND | the ground that belongs to #28 in the same ICC connector. Not any chassis point: it is the return for the 12 V on pin 1. The planned pass-through loom brings both out together |

While Nova holds the line at 12 V the tap sees a steady high on TAP_A ("no activity (high)"). What the ICC
does on the line shows while the factory picture is on.

**What the card does,** about 6 s after it powers up, and again whenever asked:
1. Resting voltage of A, B, C (ADC; reads up to about 3.3 V, higher shows as "clamped").
2. Edge timing of each line for 0.5 s: no activity, serial (bit rate, idle level, LIN break + sync),
   PWM (frequency, duty), a bus too fast to time in software, or activity with no pattern.
3. Listen-only CAN on the B/C pair (J4 pins 2 and 3) at 500k, 250k, 125k, 1M, 83.3k, 100k, 50k, 33.3k (CAN FD accepted;
   the data rate is tried at 2M, 1M, 4M when frames come with errors). The rate that receives frames
   without errors wins. 83.3k and 33.3k are set within 0.1 %.
4. Live view of the answer: CAN frames (only those whose data changed, unless asked for all), decoded
   serial bytes, or the PWM frequency and duty updated twice a second. A quiet line that comes alive
   starts discovery again.

**Reading the answer.**
* Without anything else: the card LED blinks a count every 4 s while the takeover is off:
  1 CAN, 2 LIN, 3 serial, 4 PWM, 5 fast bus but no CAN frames (check that both wires of the pair are on B
  and C), 6 activity with no pattern, 7 no activity.
* In detail: `fw/tools/novamon.py <Nova link UART>` prints the result, the voltage on each line, and the
  live data with changed bytes highlighted. Touch the screen and watch which frames or bytes change.
  It sends heartbeats that keep the factory picture, so the car's screen is not taken over.
  It also prints the wake line's state when it changes: held at 12 V by Nova or not, the level read
  back, and a fault if the line stays low while driven.

The edge timing uses one interrupt per edge, so it times signals up to about 100 kbit/s on B and C (on A,
the wake wire, up to about 1 kHz: its 100k and 1 nF filter is 0.1 ms); faster buses are
reported as "fast" and identified by the CAN sweep instead. The analysis is in `fw/lib/tapscan`, tested
with synthetic UART, inverted UART, LIN, PWM, fast and random signals.

## Open questions for the software

1. **CAN signals.** Which bus and frame carry gear, speed and ignition on the Ocean. (Until gear and speed are
   decoded, the transmit gate refuses every remote command as "not parked".) The Ocean Live phone app reads
   the car with UDS requests through an OBD adapter; the supervisor is listen-only, so it needs broadcast frames.
   Candidate source: the community IBUS DBC files (oceanscape, Pulse users). **[verify on the car]**
2. **CarPlay / Android Auto:** not used. Nova is Android the whole time (decided Nov 2026).
3. **Panel timing** for the DSI output: read from the card (ICC pixel clock) on the first car.
4. **Cable #28** (display wake line). On the bench display: the current it draws at 12 V, and whether the
   ICC pulls it low actively while Nova holds it (design doc 4.4, bench checklist). The 300 ms / 2 s
   fault timing in lib/wake may need changing once that is known.
5. **Touch over the HSD link.** Find the display's touch controller through the DS90UB941AS (I2C address,
   report format, start-up commands); the touch decoder and USB HID follow from the answer.
