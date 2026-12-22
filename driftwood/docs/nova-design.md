# Ocean Live Nova: hardware design

Draft 4, 26 Nov 2026 (SuperNova gets LTE Cat-4 and remote commands). This is a starting design, not a released spec. Anything marked
**[verify]** has to be confirmed on a car or a bench before parts are ordered.

## 1. The product line

| Product | What it is | Who buys it |
| --- | --- | --- |
| **Nova Light** | The existing cellular CAN reader. Reads the car, sends telemetry to the cloud. | Owners who want data, remote status and ABRP without touching the screen. |
| **Nova Flare** | The screen takeover unit **without** its own cellular or telematics. It plugs in between the car harness and the owner's Nova Light, reads the same CAN buses for its dashboard, and leaves cloud, remote status and location to the Light. | Nova Light owners upgrading. Sold at a discount. |
| **Nova Quasar** | Nova Flare with the LTE Cat-4 modem fitted, so it streams without a phone. Same board. | Light owners who want streaming without a hotspot. |
| **SuperNova** | One box: screen takeover, CAN reader, telemetry, LTE-M + LTE Cat-4, GNSS, **remote commands** (lock, climate). | New buyers who want everything. |

Rule that holds the line together: a Light owner never pays twice for what the Light already
does (LTE-M telemetry, data plan, GNSS, cloud) and never has to change, open or re-flash
their Light.

| Feature | Light + Flare | Light + Quasar | SuperNova |
| --- | --- | --- | --- |
| Screen takeover, Android apps, dashboard | Yes | Yes | Yes |
| 12V monitoring and telemetry | Yes (Light) | Yes (Light) | Yes |
| GNSS (where the car is) | No: the Light has none | No: the Light has none | Yes: its own GNSS U.FL (J9, active antenna) on the Core board |
| Streaming without a phone (LTE Cat-4) | No, phone hotspot | Yes | Yes |
| Remote commands while parked | No (section 6.4) | No (section 6.4) | Yes |

> Naming follows a star theme: Nova Light (the existing reader), Nova Flare (a star brightening: adds the screen), Nova Quasar (quasi-stellar radio source: adds the LTE radio) and SuperNova (everything).

## 2. What we are competing with

The OceanLink Pulse ([oceanlinkpulse.com](https://oceanlinkpulse.com/)) is the reference
point. From its public install guide and shop pages:

* Sits behind the center console trim and connects **inline on the HSD video cables**
  between the ICC (Integrated Cockpit Controller) and the center display.
* Power: the ICC's fuse **RF22 (15 A)** moves into the Pulse harness, which then feeds the ICC.
* Taps **wire #28 on the ICC connector**: the display's wake line; the Pulse puts 12 V on it (4.4) **[verify]**.
* Reads CAN from the **Spider Port, pins 11, 12, 13, 14** (two buses). The vendor says the
  Ocean needs at least two CAN buses.
* Has a cellular modem (it overheated under continuous streaming and needed a PCB respin).
* Wireless CarPlay and Android Auto, Android apps (Netflix, etc.), cloud SoC/12V, ABRP.
* **$500 (US)** as of Nov 2026 (launched at $399); €544 (EU) at launch. Six months of development.
  Batches of ~50.

What Nova should do better:

1. **Fail to factory.** If Nova loses power, crashes or is unplugged, the car must look and
   behave exactly as stock. The Pulse log mentions the screen "constantly switching on and
   off" during development; we design that failure out in hardware (section 4.2).
2. **Respect the 12V battery.** Same rule as the Ocean Live app: no keep-alive traffic, the car
   sleeps when it wants to, and Nova's sleep current is a published number.
3. **Two SKUs from one board**, so Light owners get a real upgrade path.
4. **Thermals sized for streaming** from day one (the Pulse's modem problem).

## 3. Shared platform: one board, two builds

Both new products use the same main PCB ("Nova Core"), the same enclosure and the same car
harness. Nova Flare is the Core board with the telematics section left unpopulated.

```mermaid
flowchart LR
  subgraph CAR[Fisker Ocean]
    ICC[ICC<br/>cockpit controller]
    DISP[17.1in center display<br/>+ touch]
    FUSE[Fuse RF22 15A]
    SPIDER[Spider Port<br/>CAN buses]
    BT[Car Bluetooth]
  end

  subgraph CORE[Nova Core board]
    direction TB
    BYP[Passive bypass<br/>normally closed ICC to display]
    DES[Deserializer<br/>ICC video in]
    MUX[2:1 video mux<br/>+ touch router]
    SER[Serializer<br/>to display]
    SOC[Compute module<br/>Android]
    SUP[Supervisor MCU<br/>always-on, watchdog,<br/>reverse/park logic]
    CANL[CAN transceivers<br/>listen-only]
    PWR[Power + sleep control]
    subgraph TEL[Telematics section: SuperNova only]
      LIGHT[Nova Light circuit, reused as-is<br/>nRF9151 LTE-M/NB-IoT + GNSS<br/>4x MCP2518FD CAN FD]
      CAT4[LTE Cat-4 module<br/>streaming, SuperNova and Quasar]
      TXG[CAN transmit gate<br/>one bus, SuperNova only]
    end
  end

  ICC -- HSD --> BYP
  BYP -- HSD --> DISP
  BYP --> DES --> MUX --> SER --> BYP
  SOC --> MUX
  DISP -. touch back-channel .-> MUX
  MUX -. touch .-> SOC
  MUX -. touch .-> ICC
  SPIDER --> CANL --> SUP
  CANL --> LIGHT
  SUP --> MUX
  SUP <--> SOC
  FUSE --> PWR
  SOC <-. A2DP / HFP .-> BT
  LIGHT <--> SUP
  CAT4 <-- USB --> SOC
  LIGHT --> TXG
  SUP --> TXG
  TXG --> SPIDER
```

| Block | Nova Flare | SuperNova |
| --- | --- | --- |
| Video pass-through, bypass, mux, touch router | Yes | Yes |
| Compute module (Android, apps, Nova UI) | Yes | Yes |
| Supervisor MCU (watchdog, reverse/park handoff, power) | Yes | Yes, also runs telematics |
| CAN, listen-only, same 4 buses the Light reads | Yes (dashboard data, reverse/park/wake) | Yes |
| Wi-Fi + Bluetooth (in compute module) | Yes | Yes |
| Nova Light circuit (nRF9151 LTE-M + GNSS, SIM, antenna, telematics firmware) | **No**, the owner's Light does it | Yes, copied from the Light's schematic |
| LTE Cat-4 module, its SIM and 2 antennas | Quasar only | Yes |
| Gated CAN transmit on one bus (remote commands) | **No**, footprint left empty | Yes |
| Pass-through for the Light's harness | Yes | Not needed |

Why the Flare keeps its own listen-only CAN even though the Light already reads the car:
the **reverse-camera handoff and the "video only when parked" lock must not depend on a
wireless link to another box**. Two CAN transceivers cost about a dollar; the expensive
parts (modem, SIM and data plan, GNSS, cloud) are what the Flare leaves out.

SuperNova contains the Nova Light circuit unchanged (same nRF9151, same CAN controllers,
same firmware, same cloud), plus the Cat-4 modem and the transmit gate. Flare, Quasar and
SuperNova are three assembly variants of one board.

## 4. Screen takeover

### 4.1 Video path

**Bench result (ICC opened, Nov 2026):** the ICC is a Harman unit and uses **TI FPD-Link III**. A
DS90UB940-Q1 (deserializer) brings a video input in, and a DS90UB929-Q1 (HDMI serializer, single link,
96 MHz max) drives one of the other HSD outputs. The serializer for the green HSD (centre display) is on the
underside of the board. The centre display is at least 1080p, so its link is dual-link (two pairs on the 4-pin
HSD): a DS90UB949/941AS-class part. The car was not taken further apart; the card below works with every TI
FPD-Link III combination instead of depending on the exact part.

The **video card** ([`hw/video-card/`](../hw/README.md#video-card)) cuts into the green HSD cable at the ICC,
like the Pulse:

1. **Relays released** (no power, card fault, or the supervisor says so): the ICC's HSD contacts connect straight
   to the display cable through the relays' normally-closed contacts. Pure copper, so this works with any link.
2. **Relays energised** (Nova on screen): the ICC's link lands on a **DS90UB948** on the card, which keeps the
   ICC's link alive (the ICC never loses its "display") and measures the ICC's pixel clock and link mode. The
   display's link comes from a **DS90UB941AS** fed by the SMARC's MIPI DSI (SMARC LCD0/LCD1 pins). The 941AS
   detects single or dual link and falls back to the older UB926/928 display deserializers by itself.
3. A **DIP switch** covers the options that cannot be detected (coax cable, 20 Mbps back channel, forced single
   link, takeover disabled). All off = defaults that work with every TI 92x/94x part.

Takeover needs VID_ACTIVE AND VID_SEL from the supervisor AND the card MCU's ready line (a hardware AND gate),
so reverse gear always returns the factory picture within the relay's 3 ms, whatever Android or the card MCU do.
Switching costs one link re-lock on the display (a short blank), the same as the Pulse.

Nova must output the panel's exact timing over DSI. The card reads the ICC's pixel clock (DS90UB948
FREQUENCY_COUNTER) and link mode, which identifies the panel mode **[verify the exact timing on the first car]**.

Later (v2) an FPGA can overlay small Nova widgets on the stock UI. Not in v1.

### 4.2 Fail to factory

* The relays are normally closed: with Nova unpowered, unplugged or with a blown fuse the ICC drives the
  display directly. **[verify]** the bypass at the link's data rate on the bench (Omron G6K-2F signal relays,
  two contacts in series per wire).
* The **supervisor MCU** watches the compute module. Missed heartbeat for 500 ms, or a boot that does not
  finish: VID_SEL low, relays release, factory picture.
* The relays default to released at every power-up. Nova takes the display when the card's own side is ready.
  If the DS90UB941AS doesn't lock to the display within 0.5 s, the relays release.

### 4.3 Rules the supervisor enforces (not Android)

| Condition (from CAN) | Action | Target |
| --- | --- | --- |
| Gear = Reverse | Mux to ICC (rear camera) immediately | < 100 ms; US rule FMVSS 111 needs the image within 2 s of shifting |
| Gear leaves Park | Video apps pause; navigation, music and the Nova dashboard stay | Driver distraction guidelines |
| ICC shows a warning that needs the screen **[verify which ones are on CAN]** | Mux to ICC | < 200 ms |
| Car asleep (no CAN for 10 s) | Nova shuts the compute module down | Sleep current target below |

These live in the MCU because they must work while Android is booting, updating or hung.

### 4.4 Touch, and cable #28

**Changed 2026-11-29** (from someone who worked on the OceanLink Pulse, via its Discord; no more detail given,
so each point below still needs checking on a bench ICC and display):

* **Touch rides the HSD video link**, together with the video. It does not have its own cable. The FPD-Link
  chips carry a two-way control channel (I2C pass-through and an interrupt line) beside the video, and a
  touch controller in the display is normally read through it.
* **Cable #28 is the display's wake line** (same source, later the same day): 12 V on it keeps the screen
  and the floating buttons awake. The ICC drives it. When the ICC can't talk to the display (because the
  takeover box owns the video link), the ICC toggles it between 0 V and 12 V, and the screen flashes. The
  Pulse **puts 12 V on the wire itself** to hold it high; "connected properly, it keeps it at 12 V".
  Their fault-finding rule: if the box's 12 V output is present and the wire is pierced properly but the
  screen still flashes, it is the wrong wire. The connection **must use the right ground**, not any chassis
  point. (The source calls it "the left connector"; the owner's position, right pocket looking into the ICC
  header, is the mirror view of the same plug: see the harness notes below.)
* **So the #28 connection is an output, not only a tap.** While Nova has the screen it has to hold #28 at
  12 V. **Built 2026-11-29** (both boards, before ordering; hw/README.md "Display wake output"):
  * **Where.** Video card J4 pin 1 is the #28 wire, pin 4 is #28's own ground. The listen-only input
    stays on pin 1, so Nova sees the line whether it drives it or not. It is 100k into a clamp and nothing
    else: with Nova's output off the card takes 85 uA from the line at 12 V and puts no voltage on it (the
    tap's CAN receiver, which rests at 2.5 V, is on the spare pins 2 and 3, away from the wake line).
  * **Supply.** The Nova Core's switched 12 V (`V12_SW`: behind the fuse, the TVS and the reverse-polarity
    FET; off with the car). It was not on the card before. A switch on the Nova Core (TPS1H000-Q1) sends
    it up the board connector on a spare pin (77), already limited, so the 0.3 A pin is never overloaded.
  * **When it is on.** Only when the card's relays are energised AND the card's MCU enables it
    (`WAKE_ON = RLY_ON AND WAKE_EN`, a gate on the card). The relay signal already needs the supervisor's
    two lines and the card's own "ready". So it is off with the factory picture, in reverse gear, with the
    card or its MCU not running, and software alone cannot turn it on.
  * **One way only.** A Schottky diode (SS16) in series: Nova adds 12 V and never pulls the line down. The
    ICC's 12 V and Nova's are OR-ed, and the ICC's 12 V cannot feed back into Nova.
  * **The wire leaves the box.** Current limit 145 mA (116 to 176 mA). A short to ground is tried for
    40 ms every second (0.1 W on average); the firmware also stops for 2 s when the line stays low for
    0.3 s, and reports a fault (a failed read-back is not treated as a short). A short to battery does
    nothing (the diode blocks). A TVS (SMF28A) sits on the wire at the connector. On the Nova Core the
    switch is good for 40 V (42 V for 0.4 s): enough for a suppressed load dump (35 V), which is what the
    rest of that 12 V rail is built for.
  * **On the wire.** The car's 12 V minus about 0.3 V at a few mA, minus about 0.6 V at 100 mA.
  * **Firmware and app.** The card turns the output on only while it has the display, off first when it
    gives the display back, and reports "driven", "line high" and "fault" (card status bits 5 to 7). The
    Nova app's Status screen and `novamon.py` show them (docs/software.md).
  * **Assumed, not known [verify]:** the line takes 100 mA at most (a wake line is probably a few mA).

  **Bench checklist for the wake line** (used ICC + display, before the first car):
  1. Which wire is #28 and which is its ground: colour, position, and that 12 V on it keeps the screen on.
  2. Current the line draws at 12 V (meter in series), and at 9 V and 16 V. Must be well under 100 mA.
  3. What the ICC does on the line: with a scope, while the ICC has its display and while its link is cut.
     Does it only stop driving (the line falls slowly), or does it **pull the line low actively**? If it
     pulls low, Nova's 145 mA limit will trip against it and the screen may still flash: measure how hard
     it pulls.
  4. The lowest voltage that keeps the screen awake (Nova gives about 11.4 V from 12 V, 8.4 V from 9 V at
     100 mA).
  5. With Nova holding the line: the screen stays on with no flashing for 10 minutes; the app shows
     "Held at 12 V by Nova, line high".
  6. Short the wire to ground and to 12 V with Nova holding it: nothing gets hot, the app shows the fault,
     and it recovers by itself.
  7. Factory picture, reverse gear, card unplugged, MCU held in reset: Nova's 12 V is off each time
     (meter on J4 pin 1 with the wire disconnected): it must read 0 V, not a few volts.
  8. With the card powered and the factory picture on, the screen still goes to sleep when the ICC lets
     the line go (the card's 100k input must not hold the display awake).

What this means for Nova:

* **Reading touch.** While Nova has the screen, the video card's DS90UB941AS is the serializer facing the
  display, so the card's MCU can reach the display's touch controller through the link (I2C2 already
  controls both FPD-Link chips, and the serializer's INTB is wired to the MCU). No extra wire and no board
  change. The MCU passes touches to the compute module as USB HID, as planned.
  Still to find **[verify]**: the touch controller's I2C address and data format, and any start-up commands
  the ICC sends. The card can find most of this itself: scan the display side of the link for devices, and
  log what the ICC tries to read and write through the DS90UB948 while Nova is on screen.
* **The stock UI gets no touches while Nova is shown.** The ICC's link ends at the card's DS90UB948 then,
  so the ghost-touch problem of the old plan goes away. Open question **[verify]**: whether the ICC
  complains when its touch controller stops answering, and whether the card should answer for it.
* **Nova sees no touches while the stock UI is shown.** The relays then connect the ICC straight to the
  display and the card is out of the path. So the way back to Nova can't be a touch gesture on the stock
  UI (see 4.5).
* **Cable #28 on the video card: J4.** Pin 1 is the wake line: listen-only input and the switched 12 V
  output together. Pin 4 is its ground. Pins 2 and 3 are spare listen-only inputs. Tap discovery
  (docs/software.md) still runs on the first car, to see what the ICC does on the line.
* **Harness, first generation: a pre-made tap lead, spliced like the Pulse.** The Pulse splices straight
  into the car's wire and does not touch the connector. Nova does the same. **The lead is two wires: the
  wake wire (#28, to J4 pin 1) and its ground (#28's own ground wire in the same harness, to J4 pin 4).**
  The ground is the return for Nova's 12 V on the wake line, so it must be that wire and not a chassis
  point. The lead comes ready with wire-piercing tap connectors (Posi-Tap style: nothing is cut, no crimp
  tool, and they unscrew again) and plugs into the video card's J4 through the case's TAP opening. It
  carries 0.2 A at most: thin wire is fine. To do: which wire is #28 and which is its ground (colour
  and position), from the Pulse install guide or on the first car.
* **Harness, later: a plug-in pass-through, no splice.** A short adapter between the ICC and the car's
  plug, every position straight through, with the #28 tap and its ground brought out. The ICC main
  connector is two grey pockets side by side, hybrid (small signal pins and a few larger power pins, about
  28 per pocket). It is the **Molex stAK50h 56-circuit two-bay hybrid header**: Molex 160013-4623
  ("AK50 HYB HDR ASSY 56 CKT KEY 2&3") is the exact header apart from the colour (owner, 2026-11-29; the
  ICC's is grey, so its keying or colour variant in the 160013 family is still to be pinned down). Drawing:
  https://www.molex.com/pdm_docs/sd/1600134623_sd.pdf. Still to find: the grey variant's part number, the
  mating wire-side receptacle housings and terminals (0.50 mm signal, 1.2 mm power), and the pin numbering,
  so "pin 28" can be placed. Pin numbering (owner, 2026-11-29): each bay's positions are numbered up to
  **29**, because one of the large-pin positions is a plastic blank (which is why it has 28 circuits); so
  **pin 28 is the second-to-last position**, not the last. Where: the **right** pocket, bottom row, the
  **second pin in from the bottom-right corner** (owner, 2026-11-29). This is counted **looking into the
  ICC's header** (the unit's socket, as in the photos). At the back of the car's plug, where the wires go
  in and where a splice is made, the view is mirrored: there #28 is the **second wire in from the
  bottom-LEFT corner of the pocket that mates with the ICC's right pocket**, with the plug held the same
  way up. Always confirm the wire with a meter or by its colour before tapping. Still to find: which
  position is the blank, and which pin is #28's ground. Because the mating part for the car's plug is the board header, the adapter is a small
  pass-through board (header, short wires, plug), not just a cable.

### 4.5 Switching between Nova and the stock UI

* **Switch gesture**: three-finger tap, **from Nova to the stock UI only**. While the stock UI is shown
  the card is out of the video path and sees no touches (4.4), so getting back to Nova needs another way:
  the steering wheel button below, the Ocean Live phone app, or Nova taking the screen again by itself
  (for example at the next start, if the driver chose "Show Nova when the car starts").
* **Nova home bar**: always shows a "Fisker" button to hand the screen back.
* **Steering wheel button** long-press, if a free button is found on CAN **[verify]**.
* Nova remembers the last choice per driver and starts there.

**Ghost touches.** With touch on the HSD link (4.4) the hidden stock UI should receive nothing while Nova
is shown, so this should not arise. The notes below are from the old plan (touch on cable #28) and apply
only if the bench shows the ICC still gets touches some other way:

1. Before Nova takes the screen, leave the ICC on a page where stray touches do nothing important (for
   example its media or a blank page), switched there by a CAN message or by the user, and return to it on
   hand-back. Nova's UI keeps its own controls away from the screen areas that are live on that page.
2. If #28 is a bus Nova can transmit on, mark the ICC's touch reports as released while Nova is shown.
3. Learn how the Pulse handles it (it has the same tap) before choosing.

### 4.6 Revolve screen (portrait and landscape)

Extreme and One trims have the rotating Revolve display; others are fixed. Nova reads the
orientation (CAN or from the ICC's video timing) and its UI supports both: a side rail in
landscape, a bottom bar in portrait, with a map or app on top and the Nova dashboard below.

### 4.7 Audio and microphone

Nova pairs with the car's Bluetooth as a phone would (A2DP for media, HFP for calls). No
amplifier taps, no audio wiring. The car's media buttons should reach Android over Bluetooth (AVRCP), as
they do for a phone; if they don't, the steering-wheel button frames are read from the CAN bus (listen-only)
and turned into media keys. Bluetooth is on the SMARC module (SOM-3568-SMARC: WT6354 / AP6354, Bluetooth
4.1, two U.FL antenna sockets on the module; confirm the wireless option when ordering). A microphone on a short lead clipped near the headliner
improves call and voice-assistant quality; optional on both SKUs.

## 5. Compute module

Nova is **Android the whole time**: no CarPlay and no Android Auto (decided Nov 2026). The
screen is a full Android system with its own apps, so there is no phone projection, no Apple MFi
or Google head-unit licensing, and no receiver stack to buy. Use a ready-made Android
**system-on-module** (the SMARC RK3568, see hw/):

* Netflix and other DRM apps need Widevine L1 and a Google-certified Android build, otherwise
  they stream at low resolution or not at all.
* Target: 8-core ARM, 4–8 GB RAM, 64 GB storage, dual-band Wi-Fi (5 GHz for
  hotspot use), Bluetooth 5, a display output that drives the Ocean panel's native resolution
  **[verify resolution]**.

Same module in both SKUs, so one Android build and one update channel.

## 6. Vehicle data and telematics

### 6.1 What the Nova Light is (from its board files)

From the v0.2 JLCPCB order files (BOM, placement, Gerbers, fab README; KiCad 10, 86 × 48 mm, 4 layers):

| Part | What it means |
| --- | --- |
| nRF9151 (U3) | LTE-M / NB-IoT modem and its own Cortex-M33 application processor. Its GNSS is **not used**: pin 42 is unconnected (owner decision 2026-11-16: no location). **No Bluetooth, no Wi-Fi.** LTE-M tops out around 300 kbit/s |
| 4 × MCP2518FD + 4 × CA-IF1051 | Four CAN FD buses over SPI, each with ESD protection (PESD1CAN) |
| TX links R105/R205/R305 unfitted, CH4 has no TX link | **Listen-only in hardware.** The Light physically cannot transmit on any car bus |
| Tag-Connect J4 | Programming/debug (SWD) on the board, not on the harness |
| JST GH 11-pin (J5) | The one car harness: pin 1 OBD 16 (12V, live 24/7), pins 2/3 OBD 4/5 (grounds), pins 4-11 the four CAN pairs (section 10) |
| Nano-SIM (1NCE), one U.FL "LTE" | Physical 1NCE SIM, 500 MB for 10 years. The one antenna is LTE only |
| LMR36506 buck, 2 LDOs, SMCJ28CA TVS, PTC fuse, P-FET reverse protection | 12V input chain, about 0.6 A max |
| 160k / 20k 0.1 % divider | Precise 12V battery measurement |
| 64 Mbit SPI flash | Room for firmware update images and logging |

Consequences for the design:

* **No local wireless link exists.** Bluetooth/Wi-Fi pairing between Flare and Light is
  impossible without new hardware. Dropped.
* **LTE-M cannot carry streaming.** Fine for telemetry, not for Netflix. Streaming on the
  Flare comes from the phone's hotspot (Quasar and SuperNova have their own LTE).
* **The Light's harness already carries all four CAN buses**, which is exactly what the Flare
  needs.
* **The Light cannot transmit on CAN**, so Light and Flare cannot exchange messages over the
  car's buses either. That is a good thing: neither device can disturb the car.

### 6.2 Nova Flare + Nova Light: share the harness, not a radio

The Flare does not need to talk to the Light at all in v1:

```mermaid
flowchart LR
  CAR[Car harness<br/>4 CAN buses + 12V] -->|GH 11-pin| IN[Flare: Light IN]
  IN --> TAP[Flare's listen-only<br/>CAN transceivers]
  IN -->|short on-board pass-through| OUT[Flare: Light OUT]
  OUT -->|existing GH 11-pin cable| LIGHT[Nova Light<br/>unchanged]
```

* The owner unplugs the harness from the Light, plugs it into the Flare's **Light IN**, and
  connects the Flare's **Light OUT** to the Light with a short GH 11-pin cable supplied in the
  box. Nothing on the Light is opened, cut or re-flashed.
* The CAN pairs are routed straight through the Flare's board (daisy chain), not split with a
  Y-cable. CAN FD at data-phase speeds is sensitive to stub length; a Y-cable adds a stub per
  device. Keep each tap stub under a few cm **[verify the buses' FD data rate]**.
* The Flare decodes the same CAN data as the Light, with the same decoding tables, so its
  dashboard needs no link to the Light.
* **The Light keeps doing what it does today**: 12V monitoring and its own check-ins. The Ocean Live
  app and cloud see the car as "Light + Flare". (It has no GNSS, so a Light + Flare car has no
  location.)
* Power: the Flare takes its own feed from the ICC fuse position (section 7). It does not draw
  through the Light's harness, so the Light's 0.5 A PTC fuse and its sleep behavior are
  untouched.

Later, optional (needs a Light firmware update over the air, still no hardware change): Light
and Flare exchange status (signal, GNSS fix, last upload) so the Flare can show them. This
needs a channel that does not transmit on the car's buses, so only if the 11th harness pin
turns out to be a spare data line. Not in v1.

### 6.3 SuperNova

* The Light's schematic sheets (nRF9151, SIM, antenna, power, CAN) copied into the Core board as
  a hierarchical sheet, running the Light's firmware. Same cloud, same app, same values.
* The compute module talks to the nRF9151 over a UART on the board for the dashboard and status.
* **Two modems, each doing what it is good at:**

  | | nRF9151 (LTE-M) | LTE Cat-4 module |
  | --- | --- | --- |
  | Job | Telemetry, cloud, GNSS, receiving remote commands | Internet for the compute module: streaming, apps, maps, updates |
  | Power | Constant 12V, deep sleep while parked (same as a Light) | Switched supply: off whenever the car is off |
  | Speed | ~300 kbit/s | ~150 Mbit/s down |
  | SIM | Your IoT plan, as on the Light | Separate SIM: owner's own plan or a Nova data add-on |

  Why not one Cat-4 modem for everything: Cat-4 modules idle at tens of mA, so they cannot stay
  on in a parked car without draining the 12V battery. The nRF9151 can, which is what makes
  remote commands possible while parked.
* Cat-4 part: a pre-certified module with carrier approvals, for example Quectel EG25-G
  (global) or a region-specific EC25 variant, on USB 2.0 to the compute module. Pre-certified
  saves the carrier certification work.
* Supply sized for the Cat-4 module's ~2 A transmit peaks; module on the case wall
  (the Pulse's modem overheated under continuous streaming).

### 6.4 Remote commands (SuperNova)

Lock, unlock, climate on/off, and later find-my-car (lights/horn). Nothing that moves the car,
closes a window or opens the tailgate.

**Feasibility gate first.** Whether this works depends on the Ocean, not on Nova:

* Which bus carries lock and climate requests (from the telematics unit TBOX or the ICC), and
  whether that bus is reachable from where Nova connects or sits behind the gateway (GW).
* Whether those messages carry authentication (AUTOSAR SecOC or similar). If they do, spoofing
  them is not possible without keys and the feature is dropped.
* How to wake a sleeping car's network properly (network-management frames), and what that
  costs the 12V battery.

This is done in phase 0b by capturing the buses while pressing lock and climate on the car's
own screen and key fob. If the gate fails, SuperNova still ships with Cat-4 and without remote
commands.

**Transmit hardware: two independent chips must agree.**

* Transmit is wired on **one** bus only, the command bus. The other three stay listen-only as
  on the Light.
* The transceiver's silent pin is pulled to **silent by default**. It leaves silent only when
  the nRF9151 (which received the command) **and** the supervisor MCU (which checks the car
  state on its own listen-only tap) both enable it, through a hardware AND gate.
* A hardware one-shot drops transmit after 2 s, whatever the firmware does.
* The supervisor enables transmit only when: gear is Park, speed is 0, the 12V battery is above
  12.0 V, and the message ID is on a fixed allowlist compiled into its firmware.
  Candidate allowlist entries (2026-12-02): **the ICC's lock-request message** (ID to be confirmed by a car capture) on I-CAN1 (ICC A9/A16, harness CH1,
  500 kbit/s), **pending car capture**: phase 0b must confirm the ID, the payload and that it carries no
  authentication before it goes in. Nova Key (ATECC608B + DWM3001C UWB) is in hw/README.md, Round 2.

**Command security: the cloud cannot unlock a car.**

* Commands are signed on the owner's phone with a key created when the phone is paired in the
  car. The SuperNova verifies the signature, a timestamp and a counter before doing anything. The
  Nova cloud only relays; a breach of the cloud cannot forge a command from a paired phone.
* The one weak moment is pairing: the phone's public key passes through the cloud, which could swap
  it. So the phone and the car screen each show a check code they work out from that key, and the
  owner approves only when both are the same.
* Remote commands are off by default. Turning them on needs a confirmation on the car's
  screen, so someone with only the app account cannot enable them.
* Rate limit (for example 10 per hour), and every command is shown in the app's history.

**Latency.** The nRF9151 wakes for incoming commands on its paging cycle (eDRX). A shorter
cycle answers faster but uses more 12V; start around 10–20 s, and measure.

**Light owners.** Remote commands need an always-on modem that can transmit. The Light is
always on but cannot transmit (unfitted TX links); Flare and Quasar can transmit hardware-wise
but are off while parked and cannot talk to the Light. So Light + Flare setups do not get
remote commands. Options, if you want them to:

1. A future Light revision ships with the same gated transmit circuit as SuperNova (new buyers only).
2. Trade-in: Light owners swap their Light for a SuperNova at a credit.

Fitting the TX links on an existing Light is not an option: that would be the modification we
promised not to need, and it has no gate.

## 7. Power and 12V battery

* Power from the ICC fuse position (RF22) through a fuse-tap in the Nova harness, as the Pulse
  does. The ICC keeps its own fuse.
* **Nova Flare**: switched supply only. Fully off when the car sleeps. Target < 0.1 mA.
* **Nova Quasar**: as Flare; the Cat-4 module is on the switched supply and fully off when
  parked.
* **SuperNova**: compute module, video path and Cat-4 on the switched supply; the Light circuit
  and the supervisor's wake logic on constant 12V, with the same sleep current as a Nova Light
  plus the eDRX cost of listening for remote commands. **[verify]** which
  fuse position is constant 12V near the console.
* Load-dump and cold-crank protection to automotive levels (ISO 16750-2), reverse-polarity
  protection.

## 8. Mechanical and thermal

* One enclosure for both SKUs, mounted behind the console trim where the Pulse goes.
* Aluminium case as heatsink; compute module and modem on the case wall with thermal pads.
  Size for continuous video streaming at 40 °C cabin ambient without throttling.
* Harness: HSD male/female pass-through pair at the ICC, a two-wire splice-tap lead for cable #28 (wake line and its ground), fuse-tap
  lead (RF22), CAN lead to the Spider Port,
  external combination antenna (SuperNova: Cat-4 main + diversity, LTE-M, GNSS; Quasar: Cat-4 main +
  diversity), the GH 11-pin Light pass-through (Flare and Quasar), optional mic. The aluminium
  case blocks radio, so every antenna is external. The Ocean uses custom cables, so
  the HSD pigtails are a custom part; budget for it.

## 8b. Boards

The Nova Core board (all three builds) is in [`hw/`](../hw/README.md): KiCad 10 schematics, footprints,
per-build BOMs and a fully routed 6-layer board (126 x 156 mm plus the expansion tongue, KiCad DRC clean) with JLCPCB order files
for each build in `hw/nova-core/jlcpcb/`. Read the "Check before ordering" list in `hw/README.md` first.
The video card is next, after the bench identification of the display link.

Since 2026-11-30 the two high-speed USB pairs on the Nova Core (modem, service port) run as real pairs: side
by side on the bottom layer, same length within 0.5 mm, under an unbroken ground layer. Before that the two
lines of each pair ran on different layers and paths. Details: `hw/README.md`, "USB pairs".

## 8c. Expansion connector

The SuperNova's board has gold fingers on its top edge (the rear of the case). An add-on board plugs on with a
socket, and the case gets longer. Full description: `hw/README.md`, "Expansion connector".

**It is not PCI Express.** Only the shape is: a PCIe x4 card edge, 2 x 32 contacts, 1.0 mm pitch. Never plug a
PC card into an add-on socket, and never plug the Nova Core into a PC slot.

| Contact | Signal |
| --- | --- |
| B1 B2 B3, A2 A3 | 12 V from the switched car supply, limit 1.0 A |
| B5 B6, A5 A6 | 5 V, limit 0.5 A (also the USB supply) |
| B8, A8 | 3.3 V, limit about 0.27 A |
| B10 | Small always-on 3.3 V, 50 mA budget, off by default |
| A13, A14 | USB 2.0 host port of the compute module (N, P) |
| B16, B17 | UART from and to Android, 3.3 V |
| B19, B20 | Android's I2C bus (SCL, SDA), 3.3 V |
| B22, B23 | Management bus for the add-on's ID EEPROM (SCL, SDA) |
| B24, B25 | Interrupt to the supervisor, reset from the supervisor |
| B31 with A1 | Presence loop on the two short pads |
| 16 contacts | Reserved, no copper |
| all others | Ground |

* The supervisor alone switches the four supplies, through an I/O expander on its own I2C bus. Android has no
  say over add-on power. The add-on has no wire to that bus.
* No add-on seated means no supply: the presence line clamps every enable in hardware. The I/O expander only
  reads that line through 100k, so not even a wrongly driven expander pin can open the clamps. A supervisor
  reset drops every supply.
* The limits are one resistor each and are set low on purpose. On paper the 5 A converter is already full. I
  raise them only after measuring the 5 V budget.
* Every supply pin is an output only. An add-on with its own supply cannot feed the board.
* Safety rule, unchanged: no car CAN, no CAN transmit enable, no video control, no reset or debug line is on
  the connector. An add-on can only ask Android over USB, UART or I2C. Anything that commands the car still goes
  through the signed-command path (6.4) and the supervisor's hardware gate.
* Left out for now: camera (MIPI CSI), PCIe, USB 3.0 and Ethernet. They need several fast pairs across a
  connector. 16 contacts are reserved for them.
* Not done yet: the case opening and the longer case, the supervisor firmware for the expander, the ID EEPROM
  format, the add-on mounting-hole pattern.

## 9. Build plan

| Phase | Goal | Done when |
| --- | --- | --- |
| 0. Bench rig | Buy a used ICC and display (used modules appear on eBay). Identify the serializer chips, link rate, resolution, and what cable #28 (the display wake line) does at the Pulse tap point: the wake-line checklist in 4.4 | Stock ICC drives the display on the bench and the link is fully documented |
| 0b. Remote command feasibility | Capture the Ocean's buses while using lock and climate on the car's screen and key fob. Find the command bus, gateway position, authentication, wake procedure | Go/no-go for remote commands, before the SuperNova build is laid out |
| 1. Pass-through | Board that deserializes and re-serializes with no takeover | Car behaves exactly as stock with Nova inline, 100 cold starts, no flicker |
| 2. Takeover | Mux, touch router, supervisor rules, compute module UI | Reverse handoff < 100 ms; Nova crash returns to stock in < 1 s |
| 3. Nova Flare | Light pass-through and CAN decoding | Flare dashboard matches the Light's cloud values; Light works unchanged behind the Flare |
| 4. SuperNova | Light circuit and Cat-4 merged onto the Core board | Same cloud data and parked current as a Nova Light; streaming at 40 °C without throttling |
| 4b. Remote commands | Transmit gate, signed commands, allowlist | Independent review of the gate and command path; commands refused in every unsafe state on the car |
| 5. Certification | FCC/ISED (US/Canada), CE/RED (EU), UN ECE R10 automotive EMC (EU), carrier certification for the modem (use a pre-certified module) | Certificates in hand before shipping |

## 10. The Nova Light, answered from its project files

From its design (v0.1 with the v0.2 schematic), firmware and protocol documents:

1. **J5 pin-out:** 1 = OBD 16 (+12V, live 24/7), 2 = OBD 4 (chassis ground), 3 = OBD 5 (signal
   ground), 4/5 = CH1, 6/7 = CH2, 8/9 = CH3, 10/11 = CH4 (CAN-H / CAN-L). There is no spare data
   line, so the Light + Flare status link in 6.2 has no wire to use.
2. **Buses:** CH1 the EV bus (DLC1 1/2) or OBD 6/14 in an OBD-only install, chosen in the harness;
   CH2 thermal (DLC1 3/4); CH3 body (DLC1 9/10); CH4 inverter (DLC1 17/18). Power always comes from
   the OBD port (DLC1 has no 12V). OBD-only is the default install, DLC1 the advanced one.
3. **Bit rates:** still unknown; every channel is CAN FD capable and listen-only (no 120 ohm
   termination on the board).
4. **GNSS:** none. Pin 42 is unconnected and there is no GNSS antenna.
5. **Power:** constant 12V from OBD 16. Sleep floor about 13-15 µA, 20-55 µA average with the
   default settings (design limit 20 µA for the floor); the CAN side is powered only while the car
   is awake.
6. **Firmware:** nRF Connect SDK v3.3.5 (TF-M + app, built 2026-11-20). Host unit tests pass. OTA
   is designed around MCUboot with the owner's ECDSA P-256 key and Nordic modem deltas, which is a
   different path from the Nova bootloader (section 6.3 and docs/updates.md).
7. **Cloud API:** HTTPS from the modem to `api.oceanlive.org`: `POST /device/v1/ingest` with CBOR
   frames and a per-device HMAC, plus `GET /device/v1/firmware/<rid>` for OTA. **Not built on the
   server yet**, so a Light has nowhere to upload today.

