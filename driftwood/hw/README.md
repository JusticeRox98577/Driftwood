# Nova hardware

KiCad 10 design for the **Nova Core** board: one PCB, three builds.

| Build | Fit code | Adds |
| --- | --- | --- |
| Nova Flare | `S` | Screen takeover (SMARC compute module, video card), supervisor, listen-only CAN, Nova Light pass-through |
| Nova Quasar | `P` | Flare + LTE Cat-4 M.2 modem (Quectel EM05-G) and its SIM |
| SuperNova | `F` | Quasar + nRF9151 LTE-M/GNSS (the Nova Light radio), always-on 12 V, 12 V measurement, gated CAN transmit, expansion connector; no Light pass-through |

Every part carries a `Fit` field (`SPF`, `PF`, `F`, ...). An empty `Fit` is a footprint option that is never
fitted (TX links on channels 2-4, antenna match shunts, boot-select strap).

![Top side, routed](docs/nova-core-top.png)

All copper layers: [docs/nova-core-copper.png](docs/nova-core-copper.png)

## Status

| Step | State |
| --- | --- |
| Schematics (11 sheets, 370 parts) | Done. ERC clean except 3 expected errors: the four MCP2518FD `SDO` pins share the SPI MISO line (each is high-impedance when not selected) |
| Parts | All 98 unique LCSC parts checked against JLC stock (`tools/check_bom.py`, again 2026-12-01). The nRF9151 is not stocked at LCSC (Global Sourcing or consign, as on the Light). The EM05-G card is fitted at final assembly |
| BOMs | `nova-core/bom/bom_flare.csv`, `bom_quasar.csv`, `bom_supernova.csv` |
| Layout | Done. 204 x 156 mm (126 x 156 until the second video card position, 2026-12-02) plus a 34.3 x 1.5 mm tongue on the top edge (gold fingers), 6 layers, all parts on the top side |
| Routing | **Done.** KiCad DRC: 0 errors, 0 unconnected, 0 schematic-parity issues (checked again 2026-12-01 after the USB pairs, the expansion connector and the fan header). Read "Check before ordering" first |
| JLC order files | `nova-core/jlcpcb/`: Gerber + drill zip, and BOM + CPL for each build (`fab.py`) |
| Video card | **Done.** Universal TI FPD-Link III interposer, 72 x 56 mm, 6 layers. DRC 0 errors, 0 unconnected, 0 parity issues (again 2026-12-02 after round 2). See [Video card](#video-card) |
| Display wake output (cable #28) | **Added 2026-11-29** on both boards without re-routing them: 5 parts on the Nova Core, 6 on the card. Both boards: DRC 0 errors, 0 unconnected, 0 parity issues. See [Display wake output](#display-wake-output-cable-28) |
| USB pairs | **Re-routed 2026-11-30.** The modem pair and the service-port pair were not routed as pairs. Both now run side by side on the bottom layer. See [USB pairs](#usb-pairs) |
| Expansion connector | **Added 2026-11-30.** Gold fingers on the top edge, 66 parts, sheet 10. NOT PCI Express. Nova Core: DRC 0 errors, 0 unconnected, 0 parity issues. See [Expansion connector](#expansion-connector) |
| Fan header | **Added 2026-12-01.** 2-pin JST PH header for the case fan on the switched 12 V, behind a PTC. 2 parts, sheet 11, every build. DRC 0 errors, 0 unconnected, 0 parity issues. See [Fan header](#fan-header) |
| Second video card (J13) | **Added 2026-12-02.** The same video card plugs into J13 as well and drives the driver display from DSI1 (SMARC LCD1 pins). Board 78 mm wider, sheet 12, SuperNova only. DRC 0 errors, 0 unconnected; `matecheck.py` passes for J11 and J13. See [Second video card](#second-video-card-j13) |
| Round 2 (car USB, CarPlay, UWB, overlays, Nova Key) | **Added 2026-12-02**, sheet 13, SuperNova only: car USB-C device port J1301 (OTG switch U1301), CarPlay USB-A J1302, Qorvo DWM3001C UWB U1305, ATECC608B U1307, MIPI CSI-2 from J11 to the SMARC CSI pins. Video card: DS90UB940N (CSI out) in place of the DS90UB948, FPD-Link pairs re-routed coupled and length-matched. Both boards DRC 0 errors, 0 unconnected, 0 parity issues; `matecheck.py` passes for J11 and J13. See [Round 2](#round-2-car-usb-carplay-uwb-overlays-nova-key-2026-12-02) |
| Board-to-board connector | **Fixed 2026-11-29.** The card's J1 was drawn turned 180 degrees against the Nova Core's J11 (pin n over pin 81 - n). J1 is now turned and its connections re-routed on the card; `tools/matecheck.py` checks the two boards pad by pad and `fab.py` refuses to write order files if they do not meet |

## Board

* 6 layers, **JLC06161H-1080** stack (L1-L2 and L5-L6 1080 prepreg 0.076 mm, Dk 3.91): F.Cu signal, In1 GND, In2 signal, In3 signal, In4 GND, B.Cu signal.
  GND pours on all layers, about 2,700 vias (0.45/0.2 mm signal and stitching, 0.6/0.3 power, 0.8/0.4 12 V).
* SMARC module: Geniatech SOM-3568-SMARC (RK3568, 4 GB/32 GB, Android 11; industrial grade for a car). The
  USB-C service port is on SMARC USB3 (S68/S69, VBUS detect S37), which is that module's OTG port (adb and
  Rockchip recovery flashing); its USB0 is host-only and feeds the USB hub U1205 (expansion fingers and card 2).
  DSI0 on the LCD0 pins feeds the video card on J11, DSI1 on the LCD1 pins the one on J13.
  Wi-Fi and Bluetooth are on the module (Geniatech lists them as "optional": order with wireless). The
  spec photo shows a WT6354 (AP6354: Wi-Fi 5 2x2, Bluetooth 4.1) with two U.FL sockets on the module's
  edge opposite the gold fingers; nothing goes through the SMARC pins. Two 2.4/5 GHz antennas on U.FL
  pigtails go to the enclosure wall; check the plugs clear the video card above. Bluetooth carries the audio
  (A2DP, HFP; docs/nova-design.md 4.7).
* SMARC module: 1.5 mm stack connector, so no parts under the module (top-side tracks are allowed there).
* Net classes: `USB_90R`, `LVDS_100R` (differential pairs), `CAN_120R`, `RF_50R`, `Power`, `HighCurrent`, `Wake12V`,
  `ExpPower` (12 V to the expansion fingers: 0.6 mm, 0.15 mm clearance), `Fan12V` (12 V to the fan header: 0.4 mm,
  0.15 mm clearance).
  On the 1080 stack the outer-layer pairs come out near target (USB 0.11/0.13 ~93 ohm, LVDS 0.10/0.16 ~100 ohm,
  RF 0.13 mm ~47 ohm; Hammerstad/Wadell estimates). Inner-layer pairs (In1-In4) reference planes 0.55 mm or more
  away and come out high (~125-140 ohm) on every JLC 6-layer stack: fine for a prototype at these speeds, widen
  them for production. Do not order the 2116 stack: its 0.22 mm top dielectric puts the outer pairs at ~120-130.
* Connectors on the bottom edge: 12 V power (Micro-Fit 6), USB-C service, car harness and Nova Light out (JST GH 11).
  Video cards plug on top (J11, and J13 on the right-hand extension). U.FL for LTE-M and GNSS on the right edge (SuperNova).
* Top edge: gold fingers for add-on boards (J12), between the two top mounting holes. See
  [Expansion connector](#expansion-connector).
* Fan header J1101 (JST PH 2) beside the end of the M.2 socket, right of the SMARC connector. See [Fan header](#fan-header).

## Video card

`video-card/`: plugs onto the Nova Core's J11 (its J1 sits under the card, over J11, 3.0 mm stack) and cuts into the
green HSD cable at the ICC, like the Pulse. Schematic: [docs/video-card-schematic.pdf](docs/video-card-schematic.pdf).

![Video card](docs/renders/card-iso.png)

The bench showed the ICC uses TI FPD-Link III (a DS90UB940 and a DS90UB929 on its board; the centre display's
serializer is on the underside). The card works with every TI FPD-Link III combination instead of one guess:

* **Relays released** (no power, card fault, or the supervisor says so): the ICC's HSD contacts go straight to the
  display cable through the relays' normally-closed contacts. Copper only, so this works with any link.
* **Relays energised** (Nova on screen): the ICC's link lands on a **DS90UB940N-Q1** (keeps the ICC's link alive,
  measures its pixel clock and link mode, and since 2026-12-02 hands the ICC picture to the module as 4-lane MIPI CSI-2
  for overlays; it replaced the DS90UB948, same pinout except pins 20-43), and a **DS90UB941AS** drives the display from the SMARC's MIPI DSI
  (4 lanes, enough for 1080p60 and 1920x1200). The 941AS detects single/dual link and the older UB926/928 itself.
* Takeover needs VID_ACTIVE AND VID_SEL (supervisor) AND CARD_READY (card MCU) through a hardware AND gate, so
  reverse gear always gets the factory picture back.
* **DIP switch SW1** (on = closed): 1 coax cable, 2 20 Mbps back channel, 3 force single link to the display,
  4 takeover off (factory picture only). **All off works with every TI 92x/94x part**; the card MCU applies the
  switches over I2C at power-up.
* **J4** (JST GH 4) connects to cable #28, the display's wake line, like the Pulse. Pin 1 is the #28 wire,
  pin 4 is #28's own ground from the same ICC connector (not a chassis point). Pins 2 and 3 are spare
  listen-only inputs. The card listens on all three through a resistor and clamp diodes (pin 1: 100k, so the
  card takes only 85 uA from the wake wire and puts no voltage on it; pins 2 and 3: 10k, plus a listen-only CAN
  receiver across them) and, while Nova has the screen, holds pin 1 at 12 V: see the next section. #28 is not touch
  (docs/nova-design.md 4.4): touch comes over the HSD link through the DS90UB941AS, and the STM32G0B1 sends
  it to the SMARC as USB HID.

### Display wake output (cable #28)

12 V on cable #28 keeps the centre screen awake. While Nova has the screen the ICC toggles the line and the
screen flashes, so Nova holds the line at 12 V itself (docs/nova-design.md 4.4). Not verified on our
hardware yet.

| Where | Part | What it does |
| --- | --- | --- |
| Card | U403 74LVC1G11 (C282348), R409 100k, C408 | `WAKE_ON = RLY_ON AND WAKE_EN`. `RLY_ON` is the relay gate's output, so the 12 V can only be on while the relays are energised. `WAKE_EN` is MCU pin PB6 (100k pull-down) |
| Card to core | J1/J11 pin 78 | `WAKE_ON`, 3.3 V logic. 100k pull-down on the Nova Core (R903): no card, no 12 V |
| Nova Core | U901 TPS1H000AQDGNRQ1 (C2653764), R901 3.3k, R902 100k, C905 100 nF/50 V | High-side switch from `V12_SW` (the protected switched 12 V). Current limit 0.8 V x 600 / 3.3k = **145 mA** (116 to 176 mA). In a short it tries for 40 ms every second (R902 pulls DELAY up: auto-retry) |
| Core to card | J11/J1 pin 77 | `WAKE_12V`. Pins 75 and 79 beside it are GND. The connector pin is rated 0.3 A; the limit keeps it under 0.18 A |
| Card | D405 SS16 (C2481) | In series: Nova can only add 12 V. It never pulls the wire down and the ICC's 12 V cannot feed back |
| Card | D406 SMF28A (C353291) | TVS on the wire at J4 (28 V stand-off, 45 V clamp, cathode to the wire) |
| Card | R406 100k, C409 1 nF, D402 BAT54S | Read-back to the MCU (PA3 ADC, PB3). 12 V on the wire reads as full scale. The card takes 85 uA from the wire at 12 V (0.12 mA at 16 V), also when it is unpowered, and nothing else on the card loads the wire (the diode and the TVS leak about 1 uA): an undriven wire reads 0 V. (Was 10k and the CAN receiver's CAN-H pin: 0.85 mA, and about 2.5 V of bias on the wake wire.) |
| Both | Net class `Wake12V` | `WAKE_12V` (both boards) and `TAP_A` (card): 0.15 mm clearance, the same as `V12_SW`, and 0.25 mm tracks all the way on the card. Not 0.2 mm: the DF40 pads are 0.17 mm (plug) and 0.2 mm (receptacle) apart |

Off by default: with the MCU in reset or not programmed (pull-down on `WAKE_EN`), with the card unpowered
(the gate has no supply; pull-down on `WAKE_ON`), and whenever the relays are released (factory picture).
The supervisor dropping `VID_SEL` (reverse gear) or `VID_ACTIVE` turns it off through `RLY_ON`, without any
firmware. The switch is off within 0.1 ms; a relay takes over 1 ms to release.

Numbers. On the wire: 12 V minus about 0.3 V at a few mA, minus about 0.6 V at 100 mA (switch 1 ohm, 2 ohm
hot; SS16 about 0.45 V). Short to ground: at most 176 mA, 2.8 W in U901 at 16 V for 40 ms, then 1 s off:
0.11 W on average. Short to battery: D405 blocks, nothing flows. Assumed load: 100 mA at most
**[verify]**; a wake line is probably a few mA.

Load dump. U901 is the lowest-rated part on `V12_SW`: 40 V operating, 42 V for 400 ms. D101 (SMCJ28CA) starts
to conduct at 31 to 34 V and reaches its 45 V clamp only at 33 A, in short surges. In a suppressed load dump
(35 V class) the rail stays near 35 V, inside U901's rating: the same basis as the 35 V bulk capacitor C104 on
that rail. An unsuppressed load dump (87 V class) is outside what the Nova Core is built for. A lower TVS
(SMCJ24CA, 38.9 V clamp) was considered and rejected: it starts to conduct at 26.7 V, so it would conduct for
the whole of a 35 V load dump and in a 24 V jump start, and burn out.

How it was put on the routed boards: `tools/addparts.py` (adds footprints from parts.json at given
positions, keeps all routing) and `tools/addtracks.py tools/wake_routes.json` (the new tracks and vias, by
hand; two card signals finished with `finroute.py`). The positions are also in `ADDED` in `layout.py` and
`card_layout.py`: a rebuild puts the new parts in the same place and every old part where it was (checked).
On the Nova Core three redundant GND stubs and one GND via inside J11 made room for pin 77's escape, and one
GND stub there is narrower (0.5 to 0.23 mm). Five GND stitching vias that sat on the new pads are gone (three
on the Nova Core, two on the card). The renders and PNGs in `docs/` are from before this change.

Review fixes, the same day. Nova Core: the `WAKE_12V` via at J11 moved 0.05 mm and one neighbouring track
(`LCD0_BKLT_PWM`) 0.055 mm, for the 0.15 mm class clearance (`wake_routes.json`, section `nova-core-clearance`).
Card: J1 turned 180 degrees (see check 7 below), C409 added, the CAN receiver moved from pins 1/2 to pins 2/3
of J4. For that, the 24 nets on J1 and the three tap wires were taken off the card and routed again
(Freerouting 1.9 with every other track marked `(type protect)` in the DSN, so nothing else moved; two short
connections by `finroute.py`, one GND pad by hand), then `gndfan.py` and `tidy.py`. No other card track changed.
The `video-card` section of `wake_routes.json` is the first version of those routes and no longer matches the board.

Ordering: `video-card/jlcpcb/video-card-gerbers-drill.zip` (6 layers, 1.6 mm, JLC06161H-1080, ENIG) and
`bom_video-card.csv` + `cpl_video-card.csv` (150 placements since round 2). **Two-sided assembly**: J1 (the DF40 receptacle) is on
the bottom. The two Rosenberger HSD plugs (D4S20L-40MA5-Z, code Z fits every cable colour) are not stocked at LCSC:
JLC Global Sourcing, or buy and consign them.

Check before ordering the card:
1. **HSD pairs**: pair A = pins 2/4 (A+ = 4), pair B = pins 1/3 (B+ = 3).
   On the card L0 = pair B, L1 = pair A, and the bypass is 1:1 on all four pins. The display side
   (DS90UB941AS) corrects a swapped dual link itself; the DS90UB940N has **no** port-swap or P/N-invert register, so
   a crossed ICC pair has no software escape (0R cross-over options were left out: stubs at 2.6 Gbps).
2. **Bypass at full speed**: two Omron G6K-2F contacts in series per wire; confirm on the bench that the display
   still locks with the card unpowered.
3. **Panel timing**: Nova must output the panel's exact timing over DSI; read the ICC's pixel clock from the 940N
   on the first car.
4. **SMARC module** must put MIPI DSI on the LCD0 pins (SMARC 2.1 alternate function). LCD1/DSI1 drives the second
   card on J13 (see [Second video card](#second-video-card-j13)).
5. **Mounting**: three M2.5 holes. The HSD plugs need ~30 N to mate, so the card must be screwed to standoffs
   (main board or enclosure bosses); the Nova Core has no matching standoffs yet.
6. The FPD-Link pairs are routed as coupled, length-matched 100-ohm pairs since 2026-12-02 (lengths in
   [Round 2](#video-card-round-2)). The DSI pairs were routed by the autorouter, not as coupled pairs: review their length match.
   DSI after the J1 re-route (2026-11-29): 31 to 36 mm per wire; P to N difference 2.0 mm (clock), 2.1 mm
   (lane 0), under 0.5 mm (lanes 1 to 3). The two wires of a pair are often on different layers, and about
   110 mm more track than before runs on the In1 GND plane (535 to 648 mm in total).
7. **DF40 orientation: fixed 2026-11-29, one thing left to look at.** The card is drawn in the Nova Core's
   coordinates. J1 used to be turned 180 degrees against J11 (J1 pin n over J11 pin 81 - n), so no signal
   met its partner. J1 is now turned (`card_layout.py`: 180 before the flip to the underside) and re-routed:
   every J1 pad lies over the J11 pad with the same number and the same signal. `tools/matecheck.py`
   compares the two board files pad by pad, by position and by net, and `fab.py` runs it for both boards.
   The check is on the copper, so it holds whatever a library calls pin 1. Left to look at: the DF40 has no
   key and also mates turned 180 degrees, so the card's outline, mounting holes and HSD plugs are what fix
   the right way round at assembly; and compare the two KiCad footprints with the Hirose drawing once (not
   reachable from here) for pad size and position.
8. **Wake line load and behaviour** (bench display, before or right after ordering): current drawn by cable
   #28 at 12 V; whether the ICC pulls the line low actively while Nova holds it (then the 145 mA limit trips
   and the screen may still flash); the level the display needs to stay awake. List in docs/nova-design.md 4.4.
9. **D406 polarity in JLC's preview.** The SMF28A is one-directional: the cathode bar must be on the J4 pin 1
   side. Its placement turn comes from the EasyEDA footprint's pad numbers (`jlc_place.json`).
10. **MCU pin voltage with 12 V on the wire.** The read-back pin (PA3, an ADC input) sits at about 3.5 V
    (3.3 V + the BAT54S drop at 85 uA) for as long as the line is high; the clamp now carries 85 uA instead
    of 0.85 mA. Check the STM32G0B1 datasheet limit for a 5 V tolerant pin used as an ADC input (could not
    be fetched here). The BAT54S leaks more when hot (a few uA at 85 C): through 100k that can lift a
    low line by a few tenths of a volt at the pin, well under the 3.0 V threshold.

Regenerate: `python3 tools/card_build.py` (schematic), `/usr/bin/python3 tools/card_layout.py` (placement, wipes
routing), then route with the same flow as the main board using `PCB=video-card/video-card.kicad_pcb`, and
`python3 tools/bom.py video-card && /usr/bin/python3 tools/jlc_rot.py video-card && /usr/bin/python3 tools/fab.py video-card`.
For a small change keep the routing: `card_build.py`, then `/usr/bin/python3 tools/addparts.py video-card REF=x,y,rot ...`
(also brings values, pad nets and the LCSC fields of the parts already on the board in line with parts.json),
route the new nets (`addtracks.py`, `finroute.py`), then the BOM, `jlc_rot.py` and `fab.py`.
After any change to J1 or J11: `/usr/bin/python3 tools/matecheck.py` (fab.py runs it too).

## Second video card (J13)

Added 2026-12-02 (sheet 12, `tools/video2_route.py`, `tools/video2_routes.json`). J13 takes **the same video card**
as J11: same gerbers, same BOM, same firmware image. It drives the driver display (instrument cluster side) from
the SMARC module's second DSI output. SuperNova only: every sheet-12 part is fit F; Flare and Quasar have no J13
and keep card 1 on the root I2C bus through two 0R links (R1208/R1209, fit S/P).

### Pinout differences

J13 is the same Hirose DF40C-80DP-0.4V(51) (C294544) as J11, and pin n of J13 has the function of pin n of J11:

| J11/J13 pins | J11 (card 1) | J13 (card 2) |
| --- | --- | --- |
| 3/5, 9/11, 15/17, 21/23 | LVDS0_0..LVDS0_2 lanes, LVDS0_CK clock (SMARC LCD0, DSI0) | LVDS1_0..LVDS1_2, LVDS1_CK (SMARC LCD1, DSI1) |
| 27/29 | LVDS0_3 | LVDS1_3 |
| 33/35 | USB_VID (SMARC USB1) | USB_VID2 (hub U1205 port 2) |
| 53, 55, 57 | VID_SEL, VID_ACTIVE, VID_LOCK | VID2_SEL, VID2_ACTIVE, VID2_LOCK |
| 59, 61 | CARD_RST_N, CARD_INT_N | CARD2_RST_N, CARD2_INT_N |
| 63, 65 | CARD1_SCL, CARD1_SDA (I2C switch channel 0) | CARD2_SCL, CARD2_SDA (channel 1) |
| 69, 71, 73 | LCD0_VDD_EN, LCD0_BKLT_EN, LCD0_BKLT_PWM | LCD1_VDD_EN, LCD1_BKLT_EN, LCD1_BKLT_PWM |
| 77, 78 | WAKE_12V, WAKE_ON | WAKE2_12V, WAKE2_ON |
| power, GND | V5 (39/41/43 and even), V3V3M, GND | the same nets |

SMARC pins for DSI1 (LCD1, SMARC 2.1 alternate function): S108/S109 clock, S111/S112 lane 0, S114/S115 lane 1,
S117/S118 lane 2, S120/S121 lane 3. Control: S116 LCD1_VDD_EN, S107 LCD1_BKLT_EN, S122 LCD1_BKLT_PWM. The card's
DS90UB941AS uses its DSI0 input on both positions, so J13 carries DSI1 on the pins where J11 has DSI0. The even
pins 3-29 of J11 that carried LVDS1 until now are open: the card never used them (its DSI1 inputs are open).

### I2C

Both cards answer at the same fixed addresses, so the supervisor's card bus (CARD_SCL/SDA, I2C2) now goes through
**U1202 TCA9546A** (C201653, 0x70, 4-channel switch): channel 0 = CARD1_SCL/SDA to J11, channel 1 = CARD2_SCL/SDA
to J13, 4.7k pull-ups to V3V3_AON on each channel. RESET is SUP_NRST: a supervisor reset opens every channel.
Firmware writes 0x01 to 0x70 before talking to card 1 and 0x02 for card 2 (on Flare/Quasar 0x70 does not answer
and card 1 is on the root bus). Card MCU addresses must stay clear of 0x70, 0x74 and 0x75. JLC has no Basic I2C
switch or mux; the TCA9546A is an Extended part (one more loading fee).

### Card 2 control lines (GPIO)

The SMARC and the supervisor have no free pins for five more lines, so they come from **U1203 TCA9539** (C131972,
the part already used as U1001) at **0x75** (A0 high) on the root card bus, next to U1001 at 0x74. INT joins
CARD_INT_N (open drain, wired-OR with card 1 and U1001). RESET = SUP_NRST.

| U1203 pin | Net | Dir | Default (reset, pull) |
| --- | --- | --- | --- |
| P00 | VID2_SEL_X | out | low (100k R1210) |
| P01 | VID2_ACTIVE | out | low (100k R1211): stock picture |
| P02 | CARD2_RST_N | out | input after reset (released) |
| P03 | VID2_LOCK | in | 10k pull-down R1213 |
| P04 | CARD2_INT_N | in | 10k pull-up R1212 |
| P05-P17 | GND | - | firmware leaves them inputs |

**VID2_SEL = VID_SEL AND VID2_SEL_X** (U1204 74LVC1G08, C282347). Card 2 can only show the Nova picture while the
supervisor holds card 1's VID_SEL high, so reverse gear and the missed-heartbeat rule put the factory picture back on
**both** displays in hardware, whatever the expander or its bus does. LCD1_VDD_EN/BKLT_EN/BKLT_PWM come straight
from the SMARC (S116/S107/S122), as LCD0's do on J11. Nothing on sheet 12 touches the CAN transmit path: the
hardware CAN gate is unchanged and neither Android nor an add-on can reach the car CAN through J13.

### USB

The SMARC has no free USB port. SMARC USB0 (P60/P61), until now the expansion fingers' port, feeds **U1205 WCH
CH334P** (C5373042, 4-port USB 2.0 HS hub, 12 MHz crystal Y1201 C9002 Basic, internal LDO from V5): port 1 =
EXP_USB to the fingers (unchanged for add-ons, now behind the hub), port 2 = USB_VID2 to J13 (card 2 touch HID,
full speed), ports 3/4 unused. Card 1 stays on its own SMARC port (USB_VID). U1205 sits left of the fingers.

### New parts (SuperNova BOM, JLC prices 2026-12-02, qty 1)

| Ref | Part | LCSC | Type | Price |
| --- | --- | --- | --- | --- |
| J13 | Hirose DF40C-80DP-0.4V(51) | C294544 | Extended (already used, J11) | $0.80 |
| U1201 | TPS1H000AQDGNRQ1 | C2653764 | Extended (already used, U901) | $2.52 |
| U1202 | TCA9546APWR | C201653 | Extended, **new** | $1.16 |
| U1203 | TCA9539PWR | C131972 | Extended (already used, U1001) | $1.29 |
| U1204 | 74LVC1G08GV,125 | C282347 | Extended (already used, U309) | $0.14 |
| U1205 | WCH CH334P | C5373042 | Extended, **new** | $0.40 |
| Y1201 | 12 MHz 3225 crystal X322512MSB4SI | C9002 | Basic | $0.09 |
| R1201-R1213, C1201-C1211 | 0402/0603 passives | Basic | Basic | about $0.10 |

About $6.50 of parts per board, plus two new Extended loading fees ($3 each per order: TCA9546A, CH334P).

### Display wake for card 2

U1201 TPS1H000AQDGNRQ1 (C2653764) with R1201 3.3k (145 mA limit), R1202 100k DELAY pull-up (auto-retry), R1203
100k pull-down on WAKE2_ON (the R903 of card 2: no card, no 12 V) and C1205, fed from V12_SW, exactly the U901
circuit. WAKE2_12V is in the Wake12V class (0.15 mm clearance).

### 5 V budget with two cards

The 5 V rail (TPS54560B, 5 A) was **not changed**. On paper, with two cards:

| | Typical | Worst-case peaks |
| --- | --- | --- |
| Before J13 (module, modem, card 1, rest) | about 2.1-2.6 A | about 4.6-5.1 A |
| Card 2 (DS90UB941AS + DS90UB940N + MCU, relays) | about 0.5 A | about 0.5 A |
| Total | **about 2.6-3.1 A** | **about 5.1-5.6 A** |

Typical load fits. Worst-case peaks (module at full load, modem transmitting, both cards with relays on, add-on on
the fingers) can pass the 5 A rating. Round 2 adds the CarPlay dongle and the hub: see the
[updated budget](#5-v-budget-round-2) and the load-shedding order. Measure before relying on it; if needed, limit the add-on's 5 V share or move
the converter to a larger part in a later revision.

### Placement and board size

* Board **204 x 156 mm** (was 126 x 156): 78 mm added on the right. Two more M3 holes, MH5 (300, 126) and MH6
  (300, 252) in KiCad coordinates.
* J13 at **(254.0, 107.93)**, rotation 0 (report frame of the case scripts: 154.0, 7.93). Card 2 is card 1 moved by
  (+78, -70), same orientation: outline x 224-296, y 100-156, its HSD plugs leave over the right edge like card 1's.
* Under card 2: only J13, its 4 decoupling caps and the U1201 wake block (1.2 mm or lower). Card 1's HSD plugs now
  sit over the board extension; the parts under them are 1.2 mm or lower (U1203 TSSOP, U1204 SOT-23-5, 0402s, U801).
* U1202/U1203/U1204 sit under card 1 beside the nRF9151 block; U1205 and Y1201 left of the expansion fingers.
* Card 2 needs no standoffs on the Nova Core: the case holds both cards (bosses for all six card holes).

### DSI and USB lengths

Routed as coupled pairs with `mazeroute.py`, SMARC to J13, P/N in mm:
clock 122.01/122.04, lane 0 117.63/117.66, lane 1 117.78/117.81, lane 2 117.27/117.29, lane 3 118.53/118.77.
P/N difference under 0.25 mm in every pair; clock to lane up to 4.8 mm (about 30 ps: far inside D-PHY skew at these
rates). Inner-layer parts of the USB pairs: EXP_USB 22.42/22.59 mm, HUB_USB 23.02/23.37 mm.

### Flare and Quasar

No J13 and no sheet-12 parts on Flare/Quasar (fit F). R1208/R1209 (0R, fit S/P) join CARD_SCL/SDA to card 1's
CARD1_SCL/SDA, so card 1 sits on the root bus as before. The expansion fingers on SuperNova now see USB through the
hub (still USB 2.0 high speed). SuperNova fits J13 and both cards.

### Check before ordering (J13)

See item 18 in [Check before ordering](#check-before-ordering).


## Round 2: car USB, CarPlay, UWB, overlays, Nova Key (2026-12-02)

Sheet 13 (`carusb`) on the Nova Core and a new deserializer on the video card. Everything on sheet 13 is SuperNova
only (fit F), except the OTG switch U1301, its pull-down and the VBUS-detect diode, which every build fits because J5
goes through them. The 5 V converter, the nRF9151 and the CAN transmit gate are not changed.
Routing: `tools/round2_route.py` (`round2_routes.json`) on the Nova Core, `tools/card2_route.py` (`card2_routes.json`)
on the card. Both boards: KiCad DRC 0 errors, 0 unconnected, 0 parity issues (`fab.py`); `matecheck.py`:
"J1 on J11: 80 pads meet, nets agree" and "J1 on J13: 80 pads meet, nets agree (10 CSI pads open on purpose)".
Nova Core CPL: all parts on the top side. Card: J1 on the bottom, as before.

### New parts on the Nova Core

| Ref | Part | LCSC | What it does |
| --- | --- | --- | --- |
| U1301 | TS3USB221ARSER | C128396 | 2:1 USB 2.0 switch on the SMARC OTG port (S68/S69). S low (R1301 100k, default) = J5 service port, S high = J1301 car port. `CAR_USB_SEL` = U1203 P05 |
| D1301 | BAT54C | C37704 | VBUS detect (S37) is the OR of J5's and J1301's VBUS (R1305 1k on the car side), 100k pull-down R1302 |
| J1301 | HRO TYPE-C-31-M-12 | C165948 | Car USB-C, device role (UFP, 5.1k on CC1/CC2). The car's VBUS is only sensed: `CAR_VBUS_SNS` (20k/39k = 3.3 V) on U1203 P12. In a second 13.5 x 2.0 mm edge notch, like J5 |
| U1302, U1306 | USBLC6-2SC6 | C7519 | ESD: D+/D-/VBUS (U1302) and CC1/CC2 (U1306) at J1301 |
| J1302 | XKB U231-091N-4BLRA00-S | C2880618 | USB-A for the CarPlay dongle, used at USB 2.0 (SuperSpeed pins open). Hub U1205 port 3, ESD U1303 |
| U1304 | TPS2553DBVR | C55266 | Dongle VBUS from V5. R1308 43.2k: 0.55 A min, 0.61 nominal, 0.67 A max (TPS2553 equations), so a 0.5 A device always gets 0.5 A. EN = `DONGLE_EN` (U1203 P06, 100k pull-down: off until the supervisor allows it), FAULT = U1203 P07 |
| U1305 | Qorvo DWM3001CTR13 | C6796910 | UWB module (DW3110 + nRF52833 + antenna) on V3V3_AON. I2C target 0x61 on the supervisor's root bus. Reset = U1203 P10, IRQ = U1203 P11. SWD on J1303 (TC2030-NL pads). **LCSC stock 0: JLC Global Sourcing or consign** |
| U1307 | ATECC608B-SSHDA-T | C1518769 | Nova Key secure element, I2C 0x60 on the same bus, V3V3_AON, 100 nF |
| R1312 | 1k | | `WAKE2_ON` to `WAKE2_IN`: lets U1203 P13 hold card 2's wake switch U1201 off (load shedding) |

U1203 (TCA9539 at 0x75, sheet 12) now uses every pin: P00 VID2_SEL_X, P01 VID2_ACTIVE, P02 CARD2_RST_N, P03 VID2_LOCK,
P04 CARD2_INT_N, P05 CAR_USB_SEL, P06 DONGLE_EN, P07 DONGLE_FLT_N, P10 UWB_RST_N, P11 UWB_IRQ, P12 CAR_VBUS_SNS,
P13 WAKE2_IN; P14-P17 tied to GND (leave them inputs).

The CH334P crystal is now a 12 pF part (Y1201, C70565 X322512MOB4SI): the CH334 has its load capacitors inside
and WCH gives no value, so the lower load capacitance is the safer guess.
TCA9546A U1202 channels 2 and 3 (SD2/SC2/SD3/SC3) are unused and open: firmware never enables them.

### I2C map (supervisor I2C2, `CARD_SCL/SDA`, always on)

| Address (7-bit) | Part |
| --- | --- |
| 0x60 | U1307 ATECC608B (Nova Key) |
| 0x61 | U1305 DWM3001C (firmware TWIS address; it was 0x60 in the first draft, moved for the ATECC608B) |
| 0x70 | U1202 TCA9546A (card bus switch: 0x01 card 1, 0x02 card 2) |
| 0x74 | U1001 TCA9539 (expansion) |
| 0x75 | U1203 TCA9539 (card 2 and round 2 lines) |

Card MCUs, behind the switch, must stay clear of all five.

### UWB module

* Land pattern fixed against the DWM3001C datasheet (Rev B, Figure 5): lands 2.5 mm long, inner edges 16.27 mm
  apart across the module, the bottom row likewise reaching 1.4 mm inside the module edge. Pin 18 is VUSB (open).
* Four vias sit under the module body (GND, CARD_SCL, CARD_SDA, UWB_IRQ), at least 1.25 mm from any land. The board
  tents every via on both sides (`tenting front yes, back yes` in the board setup), so the module's round test pads
  sit on solder mask. Keep it that way.
* **PSELRESET**: pin 47 only works as reset, with its pull-up, once the nRF52833 UICR PSELRESET registers are
  programmed. The module firmware must set them, or U1203 cannot reset the module.
* **Antenna**: rule area on all layers, x 157 to 196, y 146 to 156.5 (report frame), 9.9 mm each side of the antenna.
  The antenna end is about 0.5 mm from the board edge; Qorvo advises 10 mm. Accepted for the case layout; check the
  range. No metal above or below the antenna: the plastic case lets UWB through; the aluminium case has a lid window
  with a printed plastic plug over the antenna end (`hw/enclosure/README.md`).

### CSI-2 overlays (card 1 only)

Card 1's DS90UB940N turns the ICC's FPD-Link picture into 4-lane MIPI CSI-2 (CSI0, J1 even pins 4-30) for the
module's camera input (SMARC CSI1 pins: P3/P4 clock, P7/P8, P10/P11, P13/P14, P16/P17 lanes 0-3), so Android can draw
on top of the factory picture. 1080 x 1920 at 148.5 MHz needs all four lanes (7 x PCLK = 1.04 Gbps per lane; two
lanes only reach 48 MHz). The module has one 4-lane receiver, so **card 2 (J13) has no CSI**: J13's CSI pins stay
open on purpose (`matecheck.py` allows exactly those ten pads to meet open pads), and card 2's firmware must keep the
940N's CSI output disabled.

Lengths, P/N in mm, each wire on its own board:

| Pair | Card: U201 to J1 | Nova Core: J11 to SMARC | Total |
| --- | --- | --- | --- |
| Clock | 38.47 / 38.47 | 77.19 / 78.40 | 115.7 / 116.9 |
| Lane 0 | 38.47 / 38.47 | 74.00 / 75.21 | 112.5 / 113.7 |
| Lane 1 | 38.47 / 38.47 | 76.16 / 77.59 | 114.6 / 116.1 |
| Lane 2 | 38.47 / 38.47 | 72.42 / 73.85 | 110.9 / 112.3 |
| Lane 3 | 38.47 / 38.47 | 76.00 / 77.21 | 114.5 / 115.7 |

Card: every wire 38.47 mm, skew 0, bottom-layer microstrip 0.10/0.16 mm over In4 (100 ohm, LVDS_100R). Nova Core:
coupled pairs, 0.10/0.16 mm, mostly on In2/In3; P/N within 1.43 mm (10 ps), lane to clock within 4.7 mm (30 ps,
0.03 UI at 1.04 Gbps). The inner-layer parts come out above 100 ohm on this stack (about 125-140 ohm, see Board):
fine at 1 Gbps over 115 mm for a prototype; check the eye on the first board.

### Video card (round 2)

* **U201 = DS90UB940NTNKDTQ1** (C2652188; the first draft named a part number TI does not make). **LCSC stock
  2026-12-02: 7 x KDTQ1 + 2 x KDRQ1, short of 10 cards.** The rest through JLC Global Sourcing or consigned. The
  BOM line says so.
* Straps: IDx 0x2E, MODE_SEL0 = 0 (4 CSI lanes on CSI0), **MODE_SEL1 = 0 (STP, 5 Mbps back channel, CSI0)**. The back
  channel must match the ICC's serializer; firmware changes it over I2C if the car needs another rate.
* Unused GPIO1-3/5-9 (pins 8-15): 10k pull-downs RN201/RN202 (4 x 0402 arrays, C25725), as the 940N pin table asks.
  **D_GPIO0-2 (pins 17-19) keep only the internal 3 uA pull-downs**: the planned third array (RN203) did not fit
  beside pins 16-19 and was left out. Low risk.
* **Touch passthrough links (2026-12-03).** So Nova can show parts of the factory screen (CSI capture) and let the
  driver tap them, the card has to act as the display's touch controller towards the ICC: the ICC reads touch over
  I2C through the FPD-Link back channel (the 940N forwards those reads onto I2C2, where the MCU answers as a target),
  and the touch interrupt travels back through a 940N GPIO set as a back-channel input. Which GPIO the ICC listens
  on is not known yet, so four MCU pins reach four candidates, each through 1k (R410-R413, 0402, C11702):
  PD1 -> D_GPIO3 (pin 16), PD2/PD3/PB5 -> GPIO1/GPIO2/GPIO3 (which keep their 10k pull-downs: 3.0 V high through the
  1k). GPIO0/PASS was already on PA6, so that is a fifth candidate. D_GPIO0-2 (pins 17-19) could not be reached:
  V1V2 copper and the DSI lines wall them in. Routed by `tools/bc_route.py` (`bc_routes.json`), DRC 0 errors / 0
  unconnected; firmware names them `bc-gpios` in `nova_card.dts`. Unknowns left for the car: the touch IC's address
  and protocol, the interrupt GPIO, and whether the ICC accepts an emulated controller. With the links unused the
  card behaves exactly as before. **Re-upload the video card Gerber, BOM and CPL to JLC** (4 more resistors).
* VDD12: one 100 nF per VDD12 pin next to the pin (C247-C258) on top of the earlier bank.
* The relays note is corrected: the 940N has no port-swap or P/N-invert register (see check 1 under Video card).

<a id="video-card-round-2"></a>**FPD-Link pairs** (2.6 Gbps on a dual link at 1080 x 1920 p60) are re-routed as coupled, length-matched pairs,
with the bypass relays K301/K303 (ICC side) and K302/K304 (display side). The relay rows fold so each relay's contacts
see the same skew. P/N in mm:

| Segment | L0 (pair B, pins 3/1) | L1 (pair A, pins 4/2) |
| --- | --- | --- |
| ICC jack J2 to relay COM | 16.94 / 16.94 | 23.81 / 23.81 |
| Bypass, relay NC to relay NC | 37.89 / 37.89 | 38.69 / 38.69 |
| Display jack J3 to relay COM | 19.84 / 19.84 | 21.44 / 21.44 |
| Relay NO to DS90UB940N RIN pin (through the AC caps) | 33.53 / 33.54 | 42.17 / 42.16 |
| DS90UB941AS DOUT pin to relay NO (through the AC caps) | 40.61 / 40.61 | 40.50 / 40.50 |
| Whole bypass path, J2 to J3 (relay contacts not counted) | 74.67 / 74.67 | 83.94 / 83.94 |
| Takeover, J2 to 940N | 50.47 / 50.48 | 65.98 / 65.97 |
| Takeover, 941AS to J3 | 60.45 / 60.45 | 61.94 / 61.94 |

P/N match within 0.01 mm in every lane. Lane to lane (L0 against L1 of the same link) differs by 1.5 to 15.5 mm
(10 to 100 ps); the dual-link receivers deskew the two lanes, but check that figure against the 940N's lane-to-lane
skew limit.

**Impedance assumption**: 0.10 mm tracks, 0.16 mm gap (LVDS_100R) as microstrip on F.Cu or B.Cu over the In1/In4
ground planes of the JLC06161H-1080 stack (0.076 mm prepreg, Dk 3.91): about 100 ohm differential (Hammerstad/Wadell
estimate, not a field solver; check in JLC's calculator). Not coupled: the breakouts at the relay pads and the HSD
pins (a few mm each), and the chip-side stubs from round 1 (U201 RIN and U202 DOUT to the AC capacitors). Their P/N
difference is taken up in the folds and trombones, so every lane is matched from chip pin to relay pad.

### Car wiring: harness tap, power and wake (planned)

Car-side details:

* **HSD codings**: the car's display and ICC cable ends use several different HSD codings. The card's plugs are
  code Z and mate with all of them. No GMSL anywhere: FPD-Link III only.
* **Display wake**: CID on ICC connector pin A28 (card 1 tap, J4 pin 1), cluster on A27 (card 2 tap).
* **Harness tap at the ICC main connector**: A1 constant 12 V (KL30), A10 ignition (KL15), A5 GND. This is the
  planned tap for the Nova's 12 V input and ignition sense; no harness is drawn yet.
* **Power**: a Y-split on the RF22 feed at the ICC connector with a **5 A inline fuse** for the Nova. The Nova draws
  about 1.7 A typical and 3.5 A worst at 12 V (5 V budget below at 90 % efficiency, plus fan and wake outputs).
  **Check on the car: measure RF22's peak current with the display and ICC busy; under about 10 A it is OK** to
  share the feed.
* **Lock command (Nova Key)**: I-CAN1 (ICC A9 CAN-H, A16 CAN-L) to harness channel CH1 (CAN1, CA-IF1051: fine at
  500 kbit/s classic CAN). The transmit gate is unchanged.

<a id="5-v-budget-round-2"></a>
### 5 V budget (round 2)

The 5 V converter (TPS54560B, 5 A) is **not changed**. Amps at 5 V:

| Load | Typical | Worst-case peak |
| --- | --- | --- |
| Module, modem, card 1, rest (before J13) | 2.1-2.6 | 4.6-5.1 |
| Card 2 (J13) | 0.5 | 0.5 |
| USB hub U1205 (internal LDO from V5; estimate) | 0.05 | 0.1 |
| CarPlay dongle on J1302 (TPS2553 limit) | 0.5 | 0.67 |
| Car USB-C J1301 (VBUS comes from the car, sensed only) | 0 | 0 |
| UWB U1305, ATECC608B U1307 (on V3V3_AON from the always-on converter, not this rail) | 0 | 0 |
| **Total** | **3.15-3.65** | **5.87-6.37: OVER 5 A** |

Typical load fits with room. **The worst case is over the 5 A rating**, so the supervisor sheds load (below); measure
on the bench before trusting either column.

### Load shedding

The supervisor can switch every big round-2 load itself, without Android:

1. **USB host 5 V**: `DONGLE_EN` low (U1203 P06) turns off U1304, the CarPlay dongle's VBUS (up to 0.67 A).
2. **Card 2**: U1203 P13 as an output low holds card 2's wake switch U1201 (TPS1H000) off through R1312, whatever card 2
   asks; `CARD2_RST_N` low (P02) holds card 2's MCU in reset, which releases its relays (factory picture) and leaves
   its FPD chips powered down by their PDB pull-downs.
3. **Card 1 overlays**: `VID_SEL` low (supervisor pin) drops card 1's takeover: factory picture, relays off.

Trigger: a 12 V sag on the KL30 measurement, or the known load state. The board has no input current sensor.
After steps 1 and 2 the worst case is back near the pre-round-2 4.6-5.1 A.

### Nova Key

U1307 ATECC608B holds the board identity key (P-256, generated on the chip, never leaves it) and the paired phones'
public keys. Intended flow: a paired phone signs a challenge that the ATECC608B checks, the DWM3001C measures the
phone's distance by UWB, the supervisor makes the unlock decision, and the lock command goes out through the
existing gated transmitter on I-CAN1 (CH1, 500 kbit/s).
Candidate allowlist entry (supervisor firmware): **the ICC lock-request message, pending car capture** (phase 0b must
confirm the ID, the payload and that it is not authenticated). See docs/nova-design.md, remote commands.

### Geniatech check items (SOM-3568-SMARC)

* MIPI DSI1 on the SMARC LCD1 pins (S108-S121) with S107/S116/S122 (card 2; see item 18 below).
* The 4-lane MIPI CSI-2 receiver on the SMARC CSI1 pins (P3/P4 clock, P7-P17 lanes 0-3), at 1.04 Gbps per lane, and an
  Android camera path (V4L2 / camera HAL) for an RGB888 or YUV422 source with no sensor driver behind it.
* USB device mode on the OTG port (S68/S69) under Android, for the car port, and that it re-enumerates cleanly when
  U1301 switches between J5 and J1301 while VBUS detect stays high.
* USB0 (P60/P61) host to the hub (CarPlay dongle, card 2 touch, expansion), SER3 (P140/P141) and I2C_GP (S48/S49).
* The module's peak 5 V current (the largest line in the budget).
* The certified Wi-Fi antenna part number (FCC section below).

### Firmware follow-ups

* **Supervisor (STM32G0B1)**: TCA9546A channel select; U1203 driver for the pin map above; `CAR_USB_SEL` policy
  (default low = service port; switch to the car only when `CAR_VBUS_SNS` is high and no service cable is in);
  `DONGLE_EN` and the dongle fault; the load-shedding steps; UWB reset and IRQ; ATECC608B provisioning (configure,
  generate the key, lock the zones) and pairing; the command allowlist with the lock message pending capture.
* **DWM3001C (nRF52833)**: TWIS target at 0x61 on P0.04/P0.05; **PSELRESET programmed**; IRQ on P0.14 (active high,
  100k pull-down); flashed over J1303 (TC2030).
* **Card MCU**: card 1 enables the 940N's CSI0 output, card 2 keeps it off; back-channel rate (MODE_SEL1) over I2C if
  the car needs another; I2C addresses clear of 0x60/0x61/0x70/0x74/0x75.
* **Android**: capture the ICC picture from CSI and draw overlays; USB gadget on the OTG port for the car; USB host
  for the CarPlay dongle behind the hub.

### Other numbers

* USB pairs: car `CAR_USB_P/N` 110.8 / 105.9 mm (switch port 2 to J1301, mostly In2, 3-4 vias), dongle `DONGLE_USB_P/N`
  240.9 / 240.9 mm (hub port 3 to J1302, In3). Both run 90-ohm geometry (0.11/0.13 mm) on inner layers, so the
  impedance is above target (see Board). The dongle pair is long for high speed: check that the dongle enumerates at
  480 Mbit/s on the first board.
* New placements in the SuperNova CPL: 415 in all (`cpl_supernova.csv`), every part on the top side.


## USB pairs

Re-routed 2026-11-30 with `tools/usb_pairs.py` (`tools/usb_routes.json`). Checked with KiCad DRC after each step.

| Pair | Before | Now |
| --- | --- | --- |
| Modem, `WWAN_USB_P/N` (J6 pins 7/9 to SMARC P65/P66) | P 111 mm on In1 and B.Cu, N 106 mm on In3 and In1, tens of mm apart | Side by side on B.Cu for 85.0 mm of 89.8 mm, 0.11 mm tracks, 0.13 mm gap. P 89.82 mm, N 89.81 mm. 2 vias per line (one at each connector). 6 bends |
| Service port, `USB0_P/N` (SMARC S68/S69 to the ESD part U601) | P 107 mm on In4, N 95 mm on In3: different layers, 12 mm difference | Side by side on B.Cu for 87.2 mm. P 92.58 mm, N 93.01 mm (0.43 mm apart) from the SMARC pads to the two old vias at U601. 2 vias per line. The wiring between U601 and the USB-C socket is unchanged |
| Video card touch, `USB_VID_P/N` (SMARC P69/P70 to J11) | Side by side on In1, 0.5 mm centre to centre (0.39 mm gap, not 0.13), 43.5 and 43.2 mm, 2 vias per line | Not changed. It is full-speed USB (12 Mbit/s, the card's STM32), where the gap does not matter. A bottom-layer lane to J11 is blocked by the LVDS tracks |
| Expansion, `EXP_USB_P/N` (SMARC P60/P61 to the fingers) | new | Side by side on B.Cu for 54.5 mm, both lines 64.61 mm, 2 bends, one via per line at the SMARC connector plus one stub via per line under the ESD part |

* All three bottom-layer pairs run under the In4 ground layer. The router treats any other net's track on In4 as
  a wall, so the pairs do not cross a cut in their reference layer.
* They keep 3 mm from the switching converters U101/L101, U102/L102 and U103/L103, and 1.5 mm from the small
  always-on converter U104/L104 (the only free lane to the USB-C socket passes there).
* `KL30_MEAS` (the gated 12 V measurement, DC) crossed the service-port lane on B.Cu. It moved to In3.
* `USB0_VBUS_DET` was not in the way (In2/In3, south of the connector row). It is unchanged.
* The pairs keep the class width and gap over the coupled length. The fan-outs at the connectors (0.5 mm and
  1.0 mm pad pitch) are 1 to 4 mm long and symmetric.
* Not measured, only calculated: the impedance (about 93 ohm by the estimate above). Check the pair in JLC's
  impedance calculator before ordering.

## Expansion connector

**Added 2026-11-30.** Gold fingers on the top edge of the Nova Core (the module end, the rear of the case),
between the two top mounting holes. An add-on board plugs on with a socket and the case gets longer. SuperNova
build (`F`); the fingers themselves are board copper and are on every board.

**The pinout is NOT PCI Express. Only the shape is.** It is a PCIe x4 card edge: 2 x 32 contacts, 1.0 mm pitch,
key between contacts 11 and 12, 1.6 mm board. Never plug a PC card into an add-on socket, and never plug the Nova
Core into a PC slot: 12 V and 3.3 V land on the wrong contacts. The silkscreen beside the fingers says
"OCEAN LIVE EXPANSION / NOT PCIe" on both sides.

The safety rule holds: no car CAN, no CAN transmit enable, no video control, no reset, power-button or debug
line is on the connector. An add-on can only ask Android (USB, UART, I2C). Anything that commands the car still
goes through the signed-command path and the supervisor's hardware gate.

### Pins

B row = top side, A row = bottom side. Contact 1 is at the right end seen from the top (x = 149.5 mm), the key
is between 11 and 12. A1 and B31 are the short pads (they mate last).

| Contact | Net | What |
| --- | --- | --- |
| B1 B2 B3, A2 A3 | `EXP_12V` | Switched car 12 V, limit 1.0 A. Output only |
| A1 | GND | Short pad. The add-on joins it to B31 |
| B4 A4, B7 A7, B9 A9, B11 A11, B12 A12, B13, B14, B15 A15, B18 A18, B21 A21, A24, B26 A26, A31, B32 A32 | GND | |
| B5 B6, A5 A6 | `EXP_5V` | 5 V, limit 0.52 A. Also the USB supply for the add-on. Output only |
| B8 A8 | `EXP_3V3` | 3.3 V, limit about 0.27 A. Output only |
| B10 | `V3V3_EXP` | Small always-on 3.3 V, budget 50 mA, off by default |
| A13, A14 | `EXP_USB_N`, `EXP_USB_P` | USB 2.0 host port (SMARC USB0) |
| B16 | `EXP_UART_TX` | UART, Android to add-on, 3.3 V (SMARC SER3) |
| B17 | `EXP_UART_RX` | UART, add-on to Android, 3.3 V |
| B19, B20 | `EXP_GP_SCL`, `EXP_GP_SDA` | Android's I2C bus (SMARC I2C_GP), 3.3 V, 4.7k pull-ups on this board. Addresses 0x50 and 0x57 are taken |
| B22, B23 | `EXP_MGMT_SCL`, `EXP_MGMT_SDA` | Management bus for the add-on's ID EEPROM (24C02 at 0x50), 4.7k to `V3V3_EXP` |
| B24 | `EXP_INT_N` | Add-on to supervisor, open drain, 100k to `V3V3_EXP` |
| B25 | `EXP_RST_N` | Supervisor to add-on, open drain, low = reset. The add-on pulls it up to its `EXP_3V3` with 10k |
| B31 | `EXP_PRSNT_N` | Short pad. Low only when the add-on is fully seated |
| A10, A16, A17, A19, A20, A22, A23, A25, A27 to A30, B27 to B30 | reserved | No copper in this revision |

Changes against the first pin list: B3 and A3 are 12 V, not ground (five 12 V contacts). In a PC slot those two
contacts are 12 V, so a wrong plug no longer shorts the PC's 12 V to ground there. It is still not safe: A9 is
ground here and 3.3 V in a PC.

### Who switches what

* The supervisor alone switches the four rails, through U1001 (TCA9539 I/O expander, I2C address 0x74 on the
  supervisor's I2C2 bus, always-on 3.3 V). Android has no say over add-on power.
* The add-on has no wire to the supervisor's I2C bus. The supervisor reads the ID EEPROM by bit-banging two
  expander pins. So an add-on cannot switch its own rails on, and cannot talk to the video card.
* Hardware interlock: every enable goes through 10k and is clamped to ground by a 2N7002 (Q1003 to Q1006) whose
  gate is the presence line (R1014, 10k pull-up to the always-on 3.3 V). No add-on seated means no rail, whatever
  the firmware says. The expander only reads that line through R1033 (100k). If the firmware ever drives P00 low
  by mistake, 10k against 100k still leaves 3.0 V on the four gates and the clamps stay closed. (Before this fix
  P00 sat directly on the gates behind a 1M pull-up, and a wrong output could open all four clamps.) The price:
  0.33 mA from the always-on 3.3 V while an add-on is seated, also when the car sleeps. I used four 2N7002 instead of one open-drain inverter chip: same function, a part the board
  already has.
* U1001's RESET pin is on `SUP_NRST`. A supervisor reset or watchdog bite makes every expander pin an input, and
  the 100k pull-downs switch all rails off. An unprogrammed supervisor gives the same state.
* The three switches share one fault line (`EXP_FAULT_N`) to the expander. The expander's interrupt output shares
  `CARD_INT_N` with the video card: the supervisor asks both who called.
* Expander pins: P00 presence (in), P01 interrupt (in), P02 reset (drive low or release), P03 always-on enable,
  P04 5 V enable, P05 3.3 V enable, P06 12 V enable, P07 fault (in), P10 management SCL, P11 management SDA.
  P12 to P17 are tied to ground: the firmware must leave them as inputs. P00 is an input too, always. A wrong
  P00 output can no longer defeat the interlock, but it would make the presence reading wrong.

### Limits

Each limit is one resistor. I set them low on purpose. Raise them only after the 5 V budget is measured (module
+ modem + video card) and the hot derating of F1 and the RF22 tap fuse are known.

| Rail | Limit | Part | Notes |
| --- | --- | --- | --- |
| `EXP_12V` | 1.0 A (0.8 V x 2500 / 2k, +/-15 %) | U1002 TPS1H200A-Q1, D1001 SS34 | From `V12_SW`. Latches off after about 3.6 ms in limit; toggle the enable to retry. About 0.5 V lower than the car supply. Follows a load dump up to 35 V |
| `EXP_5V` | 0.52 A (51.1k; datasheet 475 to 565 mA at 49.9k) | U1003 TPS2553 | From `V5` |
| `EXP_3V3` | about 0.27 A (100k) | U1004 TPS2553 | From `V3V3M` |
| `V3V3_EXP` | 50 mA budget | Q1001 load switch, D1002, U1005 XC6206 | From `V5_AON`. Own regulator: a short cannot pull down the supervisor's rail |

Every rail is an output only. D1001 blocks an add-on that has its own 12 V. D1002 sits before the regulator and
blocks back-feed into the always-on 5 V. The TPS2553 passes 1 uA backwards when off and trips at +135 mV when on
(datasheet).

Rules for an add-on board:

* 12 V input rated 40 V, with its own TVS.
* Input capacitance at most 100 uF on 12 V, 47 uF on 5 V, 10 uF on 3.3 V.
* Power the I/O only from the EXP rails or use open drain. Never drive a pin while its rail is off.
* Join A1 to B31. Put a 24C02 at 0x50 on the management bus, powered from `V3V3_EXP`.
* A board that chains to a further board puts its own USB hub and current limits in front of the next connector.
* Plug with the car off. ENIG fingers are fine for some tens of plug cycles, not for daily plugging.

Car asleep: `V12_SW`, `V5` and `V3V3M` are off, so three rails are dead whatever the expander says. The level
shifters U1006 to U1008 run from `V1V8` and `EXP_3V3`, so the signal pins are high-impedance when either is off.
Only `V3V3_EXP` can be on, and only if the supervisor chooses. Firmware rule: off while parked unless the ID says
the add-on needs standby, and then about 1 mA on average.

### Signals

* USB: SMARC USB0 (P60/P61). Coupled pair on the bottom side, 64.6 mm, both lines the same length, one via per
  line at the SMARC connector, straight into the bottom-side fingers. The ESD part U1009 is on top, so each line
  has one more via under it: a 1.6 mm stub. I accepted that stub.
* UART and Android I2C go through their own level shifters (U1007/U1008 SN74LVC1T45, U1006 PCA9306) between the
  1.8 V module pins and `EXP_3V3`. The shared shifter U501 is not used for this.
* ESD: three TPD4E05U06 right behind the fingers. This part has no diode to a supply rail. 100R in the slow
  lines, 22R in both I2C buses.

### Sockets (checked in JLC's catalog 2026-11-30)

* In line with the Nova Core: Samtec PCIE-064-02-F-D-EMS2 (C4659632, edge mount) or PCIE-064-02-F-D-RA
  (C4571870, right angle). Low stock: buy them before drawing an add-on.
* Upright: UMAX PCIE-G40111C (C48985919), Samtec PCIE-064-02-F-D-TH (C4597619).

### On the board

* The tongue is 34.3 mm wide (x 115.85 to 150.15) and its tip stands 1.5 mm proud of the old top edge, so the
  bevel touches only the tongue. A 3.5 mm notch on each side takes the socket's end walls. The notches are 8.9 mm
  deep from the tip (8.4 mm for the socket plus 0.5 mm) with 0.5 mm corner radii, so a square wall seats. Key
  slot 1.9 mm wide, round end. All numbers are named constants in `tools/layout.py` (`EXP_...`).
* Footprint `nova:Expansion_GoldFingers_2x32_P1.0mm` (`tools/footprints.py`): the PCIe x4 pad pattern without its
  own outline. The pads beside an edge are narrower (0.6 mm at the ends, 0.55 mm at the key) to keep more than
  the 0.3 mm copper-to-edge rule. One solder mask opening over each whole row. Pads end 1.3 mm before the tip.
* A rule area keeps the pours of all six layers out from the tip to 0.5 mm behind the pads.
* Parts: ESD and series resistors in a strip behind the fingers (y 107.8 to 111.0, clear of the socket and of the
  module). Level shifters below the SMARC connector (x 126 to 139). Expander and switches right of the 1.8 V
  shifter, at x 147 to 181, y 181 to 201.
* Ground contacts: a via ties both sides where both are ground. Each rail has a bar on both sides and vias.
* How it was put on the routed board: `tools/reoutline.py` (new outline, no-pour area; 39 ground stitching vias in
  the cut-outs removed), `tools/addparts.py` (65 footprints, positions in `ADDED` in `layout.py`), then
  `tools/expansion_route.py` in five steps (`usb`, `fingers`, `nets`, `gnd`, `tidy`), each applied with
  `tools/addtracks.py nova-core tools/expansion_routes.json <step>` and checked with KiCad DRC.
  `tools/mazeroute.py` is the router behind both route scripts: it searches a coupled pair as one wide track and
  splits it, so the two lines stay side by side. `expansion_routes.json` is the record of what was added.
* The new parts have about 50 vias in pads (ground pads: two rails run on In1 right under the parts, so each
  ground pad got its via before the signals were routed). Order filled and capped vias, as before.
* Routing is automatic and dense around U1001. It passes DRC. It has not been reviewed by eye in KiCad.
* The renders and PNGs in `docs/` are from before this change.

### For the case

Report frame of `hw/enclosure/supernova_board.py` (x from the left edge, y from the top edge = KiCad minus 100):

* Tongue: x 15.85 to 50.15, tip at y = -1.5 (1.5 mm past the old edge). Tip corners chamfered 0.5 mm.
* Notches: x 12.35 to 15.85 and x 50.15 to 53.65, from the edge down to y = 7.4, corner radius 0.5 mm.
* Key slot: x 37.05 to 38.95, to y = 6.9, round end.
* The mated socket's housing ends at y = 6.9. Parts behind it start at y = 7.8. The module starts at y = 11.87.
* The rear wall needs an opening for the tongue (it reaches to within 1.5 mm of the wall's inside face) and
  for the socket. The opening takes away rear vent slots: the 600 mm2 exhaust minimum must be made up elsewhere.
* The case scripts know the tongue since 2026-11-30: `supernova_board.py` has the outline and the mated socket,
  `supernova_plastic.py` has the port, its cover and a bolt-on extension section for one add-on board. The aluminium
  case has no port. See `hw/enclosure/README.md`. The side-rear vent slots make up the exhaust area (660 mm2).

## Fan header

**Added 2026-12-01.** The printed case can carry a 40 x 40 x 10 mm fan on a bridge over the heatsink
(`hw/enclosure`). J1101 feeds it from `V12_SW`, the protected switched 12 V: the fan runs while the car is awake and
stops when it sleeps. Not from 5 V: the 5 V converter is already near its limit (its budget is being reviewed
separately). Sheet 11 (`fan`), fitted on every build (`SPF`): Flare and Quasar use the same case.

| Ref | Part | LCSC | What |
| --- | --- | --- | --- |
| J1101 | JST B2B-PH-SM4-TB(LF)(SN): PH 2.0 mm, 2 pins, vertical, surface mount with two hold-down tabs | C160352 (Extended; 88,854 in stock, $0.22 at 1 pc, 2026-12-01) | Pin 1 = +12 V (`FAN_12V`), pin 2 = GND, tabs = GND. Mates a JST PHR-2 housing, the usual plug on small fans. 6.6 mm high (LCSC listing) |
| F1101 | LUTE 1206L020/60NR, PTC, 1206 | C47345581 (Extended; 38,837 in stock, $0.09 at 1 pc, 2026-12-01) | In series, `V12_SW` to `FAN_12V`. 0.2 A hold, 0.46 A trip, 60 V. Same maker and family as F2 |

* A 40 mm 12 V fan takes 0.05 to 0.1 A, so the PTC holds with room to spare when hot (hold current drops with
  temperature). A stalled fan or a pinched lead trips it; it resets when the fault is gone. 60 V, not 30 V: a short
  during a 35 V load dump puts the whole rail across the tripped PTC.
* The PTC sits at the `V12_SW` end (beside D106, whose anode pad is `V12_SW`), so the whole `FAN_12V` track is behind it.
* No diode across the fan pins. Nothing on the board switches the fan: `V12_SW` falls slowly, behind 220 uF and the
  other capacitors on the rail, and a brushless fan commutates its own coils. Add one only if the fan is ever
  switched (PWM or on/off from the supervisor).
* The fan sees what `V12_SW` sees: up to 35 V for 400 ms in a suppressed load dump, 24 V in a jump start. Most 12 V
  fans are rated to about 13.8 V; that is a risk to the fan, not to the board.
* Polarity: pin 1 is +12 V. 2-pin PH fan leads are not all wired the same way: check red goes to pin 1 before
  plugging in. The only mark on the board is the footprint's silkscreen line beside pin 1.
* Position (KiCad): J1101 at 197.9, 155.6, turned 90 degrees; F1101 at 205.5, 162.5, turned 90 degrees. In the case's
  report frame (x from the left edge, y from the top edge): the header body is x 93.65 to 98.65, y 51.6 to 59.6. That is
  below the end of the M.2 socket and the modem card, right of the SMARC connector, outside the module outline
  (module x 6 to 88), clear of the M.2 nut (H5) and the SIM holder J7. The fan lead comes down through the 1.5 mm gap
  between heatsink and lid window at the heatsink's front-right corner and over the plate edge to the plug; about
  60 mm of lead is enough.
* Routing (`tools/fan_route.py`, record in `tools/fan_routes.json`, applied with
  `addtracks.py nova-core fan_routes.json fan`): all on F.Cu, no new vias in signal nets. `V12_SW` D106 pin 2 to
  F1101 pin 1: 6.2 mm at 0.5 mm. `FAN_12V` F1101 pin 2 to J1101 pin 1: 9.0 mm at 0.4 mm (net class `Fan12V`, 0.15 mm
  clearance). GND: J1101 pin 2 to a 0.6/0.3 mm via, 4 mm at 0.4 mm; the top GND pour also takes the pad and both tabs.
  addparts.py removed four GND stitching vias under the new pads and fan_route.py one more where the GND via goes.
* Checked: KiCad DRC 0 errors, 0 unconnected, 0 parity issues; ERC unchanged (the 3 known SPI MISO errors);
  matecheck passes; both case fit checks pass with the header, the mated plug (10 mm, estimate) and the lead.

## Ordering the Nova Core at JLCPCB

Upload `nova-core/jlcpcb/nova-core-gerbers-drill.zip` (6 layers, 1.6 mm, **JLC06161H-1080** impedance stack,
via-in-pad "epoxy filled and capped": free on 6-layer boards and needed for about 100 vias, see below).
**Surface finish ENIG, gold fingers: yes, bevel 30 degrees**, single boards with a routed outline (no V-cut panel;
assembly rails only on the left and right edges). `fab.py` writes `nova-core/jlcpcb/fab_notes.txt` with these
points and a remark to paste into the order. With HASL the fingers come out tinned. JLC's help page does not say
whether a tongue between two notches can be bevelled: ask them in writing before ordering. For assembly
pick the build and upload its two files: `bom_<build>.csv` and `cpl_<build>.csv`
(`flare`: 207 placements, `quasar`: 239, `supernova`: 415, as of 2026-12-02). The nRF9151 is not stocked at LCSC: order it through
Global Sourcing or consign it. The EM05-G card is fitted by hand at final assembly.

## How it was routed

Freerouting 1.9 (run under Xvfb; 2.5 got worse with every pass on this board) routed the bulk. The last
connections were finished by `tools/finroute.py`, a small local maze router (A* on a 0.05 mm grid, with vias,
net-class clearances and local rip-up), and every change was kept only if KiCad DRC stayed clean.
The whole flow, from a placed board:

```sh
cd hw/tools
/usr/bin/python3 repair.py out.dsn --export-only   # Specctra DSN without the outer pours
# route out.dsn in Freerouting 1.9 -> out.ses
/usr/bin/python3 route_import.py out.ses           # import, restore the outer GND pours, fill
/usr/bin/python3 gndfan.py                         # a via from each GND pad to the planes
/usr/bin/python3 stitch.py 2.5                     # GND stitching grid (keeps only vias DRC accepts)
/usr/bin/python3 finroute.py [--ripup]             # finish what is still open (repeat)
/usr/bin/python3 tidy.py                           # co-located / too-close holes, dangling copper
/usr/bin/python3 fab.py                            # DRC must be clean; writes nova-core/jlcpcb/
```

`repair.py out.dsn` instead of `--export-only` deletes whatever DRC flags, rips up open nets and exports a DSN
for another router pass.

## Regenerating

The schematics and board are generated from Python. Edit the design, not the KiCad files:

```sh
cd hw/tools
python3 footprints.py        # project footprints (SMARC, M.2, SMT nuts) -> lib/nova.pretty
python3 build.py             # schematics -> nova-core/*.kicad_sch, parts.json
python3 check_bom.py         # every LCSC code against JLC stock
python3 bom.py               # per-build BOMs
/usr/bin/python3 layout.py   # board, rules, placement (needs KiCad's pcbnew module)
```

| File | What |
| --- | --- |
| `tools/design.py` | The circuit: every part, value, LCSC code, net and build fit, with the design notes |
| `tools/parts.py` | Passive part table and helpers |
| `tools/layout.py` | Board outline, rules, net classes, fixed placements and auto-placement |
| `tools/addparts.py`, `tools/addtracks.py` | Small changes to a routed board: add the new parts from parts.json, then tracks and vias from a JSON file (`tools/wake_routes.json`, `usb_routes.json`, `expansion_routes.json`, `fan_routes.json`). `addtracks.py` can also rip a net (`"rip"`) |
| `tools/mazeroute.py` | Scripted routing on the routed board: single nets and coupled pairs around the copper that is there. Writes sections for `addtracks.py`, never saves the board. Needs gcc (builds its search core on first use) |
| `tools/usb_pairs.py`, `tools/expansion_route.py`, `tools/fan_route.py` | The route scripts for the USB pairs, the expansion connector and the fan header |
| `tools/reoutline.py` | Re-draws the outline of the routed board from `layout.py` (the expansion tongue) |
| `tools/matecheck.py` | Video card J1 against Nova Core J11 and J13, pad by pad: same position, same pin number, same signal |
| `tools/round2_route.py`, `tools/card2_route.py` | Round 2 route scripts: Nova Core sheet 13 (`round2_routes.json`: prep, csi, usb, nets and fixes) and the video card (`card2_routes.json`: CSI, new parts, FPD-Link pairs) |
| `tools/video2_route.py` | Route script for the second card position J13, the I2C switch, the expander and the USB hub (`video2_routes.json`, sections in the order dsi, hub, j13, nets, fix, fix2, fix3, fix4, gnd2) |
| `lib/smarc_pinout.csv` | SMARC 2.1.1 pinout (SGeT spec table 47) |
| `lib/*_footprint.json` | Land-pattern data with sources for the SMARC and M.2 connectors |

Note: re-running `layout.py` rebuilds the board from scratch and throws the routing away. Change the routed
board in KiCad instead, and bring schematic changes over with KiCad's "Update PCB from Schematic", or use
`addparts.py` + `addtracks.py` (above: how the display wake output was added).
All pcbnew scripts load the board once per process: in KiCad 10.0.8 a second `LoadBoard` (or the Python
zone filler) in the same process returns broken objects or crashes, so zones are filled with `kicad-cli`.

## Check before ordering

Things the design assumes that need a person, a datasheet PDF or a bench to confirm:

1. **Nova Light harness pin-out.** Done (2026-11-28): J2/J3 now match the Light's J5 (1 = 12 V, 2/3 = GND,
   4-11 = CAN1-4 H/L). Both connectors moved 1.25 mm left so the routed CAN pairs line up with the new pins;
   only the 12 V pass-through was re-routed. Same harness and cable for the Light and every Nova Core build.
2. **Command bus.** Transmit is wired on CAN channel 1 (SuperNova only). Move the TX link and S-strap 0R resistors
   once phase 0b finds the bus that carries lock/climate.
3. **nRF9151 values** (decoupling, ENABLE, reset, SIM) came from Nordic's HTML pages because the PDFs were not
   reachable. Check against the nRF9151 Product Specification and Hardware Design Guidelines PDFs.
4. **SMARC footprint.** The SGeT spec and the Foxconn drawing differ by 0.25 mm on the S-row pad position and
   by 0.31 mm on the ear pads; the pads were sized to cover both. Check against the Foxconn drawing
   317-0000-1659.
5. **M.2 card screw position** (42 mm, at the socket origin + 40.25 mm) is calculated, not dimensioned in the
   socket drawing. Confirm with a sample card.
6. **SMT nut holes.** M2 uses the Sinhoo spigot (3.60 mm, hole 3.75 mm). The M2.5 hole (4.37 mm) assumes
   PEM SMTSO-M2.5 dimensions.
7. **L101** (Bourns SRP1265A) uses KiCad's SRP1245A land pattern; Bourns lists the same pads for both.
8. **5 V converter compensation.** Checked (2026-11-28) against the TPS54560B datasheet (SLVSF00, 8.2.2.11):
   TI's worked example is this exact conversion (12 V to 5 V, 5 A, 400 kHz) and uses R4 16.9k / C5 4.7 nF. C5
   changed from 6.8 nF to TI's 4.7 nF (also a Basic part, so one fewer Extended fee). With about 70 uF of derated
   output capacitance, Eq. 48 puts the crossover near 35 kHz, under fsw/10. A load-step test on the bench is
   still worth doing once there is an electronic load.
9. **Antenna matching** on the nRF9151 LTE line is 0R/DNP: tune with a VNA on the chosen antenna.
10. **Connector orientation.** Checked (2026-11-28): J1 (Micro-Fit) overhangs the bottom edge by 1.9 mm and J2/J3
    (GH) open toward it, as intended. The USB-C service port J5 sat 1.75 mm back from the edge, so most cable
    overmolds would hit the board before the plug seated: the edge now has a 13.5 x 2.0 mm notch in front of
    J5 (receptacle front 0.25 mm proud of the notch).
11. **Signals on the GND layers.** Improved (2026-11-28): 1.0 m of In4 track (several LVDS pairs ran right under
    the In3 LVDS pairs) moved to B.Cu, so In4 fills solid under In3 again; 0.26 m stays on In4, 2.0 m on In1.
    Length of the LVDS/USB pairs with no unbroken GND on the next layer: 152 mm of 931 mm before, 112 mm after
    (LVDS clocks 33-48 % down to 9-14 %). Worst left: LVDS0_1 (34 %), USB_VID (29 %), LVDS0_2 (24 %), on F.Cu over
    In1 gaps near the SMARC connector. Fine at these speeds for a prototype; worth a look in KiCad before a
    production run.
12. **Narrowed power and RF stubs.** RF checked (2026-11-28) against JLC's published stacks: the outer-layer RF
    tracks (NRF_ANT, NRF_ANT_M, GNSS_RF, 21 mm) narrowed from 0.30 to 0.13 mm for ~47 ohm on the 1080 stack; the
    0.12 mm NRF_GPS stubs are ~49 ohm. NRF_ANT/NRF_ANT_M also run 58 mm on In3 at 0.30 mm (~60 ohm, In2 tracks
    cross above): short against the LTE wavelength, tune the 0R/DNP match with a VNA. Power stubs: V5 (15 mm),
    V3V3_WWAN (8 mm), V3V3M (3 mm), NRF_VDD (9 mm) narrow where they enter fine-pitch pins; the V12_SW stubs
    (54 mm) feed only the R130/R132 dividers.
13. **Via-in-pad.** 54 vias sat in SMD pads before the expansion connector (mostly GND pads, including the nRF9151
    LGA and the QFN converters); its parts add about 50 more.
    Order "epoxy filled and capped" vias, or they will wick solder.
14. **Placement was auto-generated** around hand-placed main parts. Review the switcher loops
    (U101/D103/L101, U104/L104) and the crystal routing on the CAN controllers before ordering.
15. **Expansion connector, before the first add-on is drawn.**
    * Ask JLC in writing whether the tongue (1.5 mm proud, between two notches) can be bevelled, and which router
      bit they use in the notches (the corners are drawn with 0.5 mm radius).
    * Get the Samtec PCIE-064-02-F-D-EMS2 drawing. The 8.4 mm socket depth, the housing size and the board-to-board
      gap are from the PCIe card-edge standard and from memory, not from that drawing. They are named constants
      in `layout.py`.
    * Get Geniatech's pin list: does the SOM-3568-SMARC bring USB0 (P60/P61), SER3 (P140/P141) and I2C_GP
      (S48/S49) to the connector? The repo only knows that its USB0 is host-only.
    * Measure the 5 V budget (module + modem + video card) before raising any limit. On paper the 5 A converter
      is already full. Read the hot derating of F1 and the rating of the RF22 tap fuse.
    * Datasheet values I read (TI, 2026-11-30): TPS1H200A-Q1 pinout, current-limit ratio 2500 and 0.8 V threshold,
      latch-off delay; TPS2553 pinout, 520 mA at 49.9k, 1 uA reverse leakage when off; TCA9539 pinout and
      address 0x74; PCA9306 200k on EN/VREF2; SN74LVC1T45 ports high-impedance when one supply is at ground.
      Not read, from memory: XC6206 short-circuit current, SS34 current rating when hot, that the SMARC module
      has the 1.8 V pull-ups on I2C_GP.
    * `EXP_12V` runs 100 mm at 0.6 mm width with single 0.6/0.3 mm vias at layer changes (about 0.1 V drop at 1 A,
      calculated). Fine for 1 A. Widen it before raising the limit.
    * The interlock numbers are calculated, not measured: 3.0 V on the clamp gates with P00 driven low, against
      a 2N7002 threshold of up to 2.5 V (datasheet class, not checked on the JSCJ part). Measure on the first
      board: drive P00 low and every enable high with no add-on, and check that all four rails stay off. The
      expander's input leakage (1 uA, from memory) moves the P00 reading by 0.1 V through the 100k.
    * Supervisor firmware is not written: TCA9539 driver, the add-on power sequence, bit-banged ID EEPROM read,
      telling a card interrupt from an expander interrupt on the shared `CARD_INT_N`.
    * The ID EEPROM content and the add-on mounting-hole pattern need a short spec of their own.
    * The printed case in `hw/enclosure` has the port and an extension section; the socket's size there is from the
      Samtec catalog page, not from the full drawing.
16. **USB pairs.** Width and gap are the class values; the impedance is an estimate. The service-port pair passes
    1.5 mm from the always-on converter U104/L104.
17. **Fan header.** Heights are from the LCSC listings, not the JST and LUTE drawings (not read here): header 6.6 mm,
    PTC up to 1.9 mm; the mated PHR-2 plug (10 mm) and the lead's path through the heatsink gap are estimates. Check
    the fan's lead polarity (red to pin 1) and its rated voltage. Firmware has nothing to do: the fan has no
    tachometer or PWM line.
18. **Second video card (J13).**
    * **Geniatech must confirm the SOM-3568-SMARC exposes MIPI DSI1 on the SMARC LCD1 pins** (S108-S121, SMARC 2.1
      alternate function), with the LCD1 control pins S107/S116/S122. Without it J13 has no picture.
      **Evidence (2026-12-03):** Rockchip's own RK3568 SMARC 2.1 reference carrier (RK3568_AIoT_REF_SCH V1.1, sheet
      94.SMARC_V211, Rockchip Confidential: not kept in any repo) routes MIPI_DSI_TX1 to S108-S121 and
      MIPI_DSI_TX0/LVDS_TX0 to S125-S139. Controls there: S116 LCD1_PWREN (GPIO0_C5), S122 LCD1_BL_PWM5, S127
      LCD_EN (GPIO3_C6), S133 LCD0_PWREN (GPIO0_C7), S141 LCD0_BL_PWM4. **S107 is GPIO0_C6, used there as 4G_PWREN**,
      not a backlight pin: still a GPIO, so card 2's enable works once the Android device tree drives it.
      The same sheet has the 4-lane MIPI_CSI_RX on the CSI1 pins (P3-P17), USB3_OTG0 on S68/S69 (VBUS detect S37),
      USB2_HOST3 on USB0 (P60/P61), UART5_M1 on SER3 (P140/P141) and I2C3_M0 on I2C_GP (S48/S49): every pin this
      board relies on. It is Rockchip's carrier, not Geniatech's module, so Geniatech still has to confirm, but a
      module that follows Rockchip's reference matches our pin plan.
    * Measure the 5 V rail with both cards, the modem transmitting and the module loaded (budget above).
    * CH334P: check the WCH datasheet for the crystal (no load caps fitted, about 16 pF inside, from memory) and that
      RESET#/CDP and PGANG may stay open.
    * Card MCU firmware: I2C addresses clear of 0x60/0x61/0x70/0x74/0x75; supervisor firmware for the switch and U1203.
19. **Round 2 (2026-12-02).** See [Round 2](#round-2-car-usb-carplay-uwb-overlays-nova-key-2026-12-02).
    * Order or consign: DWM3001C (LCSC stock 0) and DS90UB940NTNKDTQ1 (7 + 2 at LCSC, short of 10 cards).
    * 5 V worst case is over 5 A on paper: measure, and write the load-shedding firmware before fitting the dongle.
    * RF22 peak current on the car (under about 10 A = OK for the Y-split with a 5 A fuse).
    * Geniatech: CSI1 4-lane receiver and Android camera path, OTG device mode, module peak current.
    * DWM3001C: PSELRESET in the module firmware; UWB range with the antenna 0.5 mm from the edge and in each case.
    * CSI and the dongle USB pair run partly on inner layers above their target impedance: check the CSI eye and
      480 Mbit/s enumeration on the first board.
    * FPD-Link lane-to-lane difference (up to 15.5 mm, 100 ps) against the 940N's dual-link deskew limit.
    * the ICC lock-request message: capture on the car before it goes on the allowlist.

## Radio approvals (FCC)

All three radios are already FCC-approved, so the SuperNova itself needs Part 15B (unintentional radiator) testing and the label, not its own radio certification. Label: "Contains FCC ID: ZJU-SOM3568SMARC, <EM05-G ID as printed on the card>, 2ANPO00NRF9151".

| Radio | FCC ID | Antenna rule |
| --- | --- | --- |
| Compute module, Geniatech SOM-3568-SMARC (Wi-Fi 5 2x2, Bluetooth 5.0) | ZJU-SOM3568SMARC (granted 2024-11-05; also covers SOM-3568J-SMARC) | 2 FPC antennas (Antenna0 also carries Bluetooth). Gain at most: 2.4 GHz 1.82 dBi, 5.2 GHz 2.66 dBi, 5.8 GHz 2.81 dBi. From the LCS test report LCSA09184093EB (section 1.1). The certified antenna is a Shenzhen Lejin FPC part (filed with the grant); ask Geniatech for its part number. |
| Quectel EM05-G LTE Cat 4 | XMR2021EM05G or XMR2022EM05G (Quectel holds both; IC 10224A-2021EM05G) | Within the gains in Quectel's grant (external / PIFA antennas were tested). The label must use the ID printed on the fitted card. Cards pulled from Lenovo laptops (label "8S: 8SSW11E39825...") are usually FCC-locked: the radio stays off until the vendor unlock command (as in ModemManager's EM05-G fcc-unlock script) is sent at start-up. |
| Nordic nRF9151 LTE-M / NB-IoT + GNSS | 2ANPO00NRF9151 | Follow Nordic's integration guide (antenna type and gain). |

Many generic "2 dBi" FPC Wi-Fi antennas are above 1.82 dBi at 2.4 GHz: check the per-band figures.

## Nova Box (2026-12-07)

`nova-box/`: Ocean Live's AI box, a small SMARC 2.1 carrier cut down from the Nova Core. Generated by
`tools/box_design.py` (`python3 tools/box_build.py`); 133 parts on 5 sheets, KiCad ERC 0 errors, 0 warnings.
Schematic PDF: [docs/nova-box-schematic.pdf](docs/nova-box-schematic.pdf). Design notes: `../docs/nova-box-design.md`.

| Sheet | What |
| --- | --- |
| power | 12 V from a fuse tap on an always-live fuse (J1 Micro-Fit): polyfuse, SMCJ28CA, reverse-polarity P-FET, TPS54560B 5 V main switched by the supervisor, LMR36510 + ME6211 always-on 3.3 V, XC6206 1.8 V, 12 V divider |
| supervisor | STM32G0B1: on when the ICC's USB has power (car on), clean Android shutdown when it goes, never on below ~11.8 V, under 100 uA off |
| smarc | SMARC 2.1 connector (Geniatech SOM-3568-SMARC now, an RK3588 module later), TXS0108E UART to the supervisor, recovery button |
| wwan | LTE Cat-4: M.2 Key B Quectel EM05-G on the module's USB1, own 3.3 V switched by the supervisor, nano-SIM (the Nova Core's parts) |
| usb | J5 USB-C to the ICC (module OTG, device): Nova Link and "car on"; J6 USB-A accessory (TPS2553, 0.6 A) |

No CAN, no video cards. Next: layout (target about 95 x 60 mm, connectors on one edge), routing, JLC files.

## Nova Box add-on (ROCK 5B+)

The Nova Box as a Radxa ROCK 5B+ plus this add-on board (`hw/nova-hat/`, schematic from `tools/hat_design.py`,
design notes in `../docs/nova-box-design.md`). It plugs onto the ROCK's 40-pin header and carries everything the car
needs: the one car plug (12 V + four CAN buses), 12 V to 5 V for the ROCK (into header pins 2/4), the supervisor,
four CAN channels (MCP2518FD + TCAN1044AV) and the DWM3001C UWB module.

![Add-on, top side](docs/nova-hat-top.png)

| | |
|---|---|
| Size | 64 x 86 mm, 2 mm corner radius |
| Layers | 4: F.Cu signals + GND pour, In1 solid GND plane (no signals), In2 signals/power, B.Cu signals + GND pour |
| Parts | 152 in the schematic, 137 placed by JLC (the rest are pads only or unfitted options) |
| Placement | All parts on top, except J2 (2 x 20 SMD socket) on the underside |
| Routing | Freerouting 1.9 (`tools/hat_route.sh`), then `finroute.py`/`fragstitch.py` for the last connections |
| DRC | KiCad: **0 errors, 0 unconnected, 0 schematic parity issues** (`fab.py nova-hat`) |
| ERC | 0 violations |
| Order files | `nova-hat/jlcpcb/`: `nova-hat-gerbers-drill.zip`, `bom_nova-box.csv`, `cpl_nova-box.csv` |

How it sits: J2 (underside) runs along the right edge over the ROCK's header, pin 1 at the bottom, the even (5 V)
row outside. The rest of the board overhangs to the left, off the ROCK, so the RK3588 and its heatsink and fan stay
uncovered. J1 (12-pin Micro-Fit, right angle) faces out of the left edge. The DWM3001C sits on the top edge with
its antenna end at the edge and a copper keep-out on all four layers over the antenna (30 x 9.8 mm).

Order notes (JLCPCB): 4 layers, 1.6 mm, any finish (no gold fingers). Assembly on both sides (J2 is on the
underside) or hand-solder J2. J1 is through-hole. The DWM3001C (C6796910) has no LCSC stock: consign it.
`jlc_rot.py` matched every part; Q1 (TO-252) and U101 (TPS54560B) match with a 0.43-0.44 mm pad offset, as on
the Nova Core: check them in JLC's placement preview.

**Check before ordering:**
1. **Standoffs to the ROCK.** The two M2.5 holes (MH1, MH2) are on the add-on's own corners for the case. The exact
   ROCK 5B+ hole positions are not confirmed (the product brief drawing is ambiguous and there is no 5B+ DXF).
   Measure a real board and check that J2 lands on the header and no standoff hits a ROCK part.
2. **J2 orientation.** Placed so pin 2 is outside pin 1 and the numbers rise upward, matching a top-mounted male
   header with the even row at the ROCK's edge. Confirm pin 1 on a real ROCK 5B+ before ordering.
3. **UWB keep-out.** Qorvo asks for 10 mm free of metal either side of the antenna. Left of the antenna is the board
   edge (2.4 mm, then air); right of it the keep-out gives about 8 mm. Fine in a plastic case; check range in the car.
4. **Power budget.** The ROCK needs 24 W without an NVMe SSD and 40 W with one. The 5 V stage (TPS54560B) gives 5 A,
   about 25 W: **no NVMe SSD** on this box.
5. **CAN pairs** are routed as ordinary 0.2 mm tracks on the class rules, not as length-matched pairs. At 5 Mbit/s
   CAN FD over these lengths (under 50 mm) that is fine.

Regenerate: `python3 tools/hat_build.py` (schematic), `/usr/bin/python3 tools/hat_layout.py` (placement, wipes
routing), `tools/hat_route.sh path/to/freerouting-1.9.0.jar` (needs a JDK with AWT, e.g. OpenJDK 21, and Xvfb),
then `finroute.py` / `fragstitch.py` with `PCB=nova-hat/nova-hat.kicad_pcb` until DRC is clean, then
`python3 tools/bom.py nova-hat && /usr/bin/python3 tools/jlc_rot.py nova-hat && /usr/bin/python3 tools/fab.py nova-hat`.

## Nova Box add-on (XPI-3576)

The same add-on redone for the Geniatech XPI-3576 (RK3576J, industrial temperature, 12 V DC in, Raspberry-Pi
40-pin header): `hw/nova-xpi/`, schematic from `tools/xpi_design.py` (`tools/xpi_build.py`), 144 parts (2 of them
the mounting holes), ERC clean. The add-on feeds the XPI 12 V through J3 (its own DC input) instead of 5 V on the
header; header pins 2/4 are the XPI's 5 V output and only run the CAN transceivers.

![XPI add-on, top side](docs/nova-xpi-top.png)

| | |
|---|---|
| Size | 68 x 64 mm, 2 mm corner radius |
| Layers | 4, 1.6 mm, **1 oz outer / 0.5 oz inner** (JLC standard): F.Cu signals + 12 V pours + GND pour, In1 **solid GND plane, no tracks of any net**, In2 signals + GND pour in the spare area, B.Cu signals + GND pour |
| Parts | 144 in the schematic, 127 placed by JLC (37 BOM lines); the 12 unfitted split-termination parts, J201/J501 (Tag-Connect pads) and J502 (USB header) are DNP in the schematic and on the board |
| Placement | All parts on top, except J2 (2 x 20 SMD socket) on the underside, alone |
| Tracks / vias | narrowest track 0.20 mm (0.15 mm allowed), clearance 0.15 mm; **367 vias, all 0.6 mm pad / 0.3 mm drill** (JLC standard via), each drilled once; smallest hole-to-hole gap 0.34 mm; no via in or within 0.15 mm of an SMD pad; copper 0.3 mm or more from the edge |
| Routing | GND fan-out first (`gndfan.py`), Freerouting 1.9 (`tools/xpi_route.py`), then `stitch.py`, `fragstitch.py`, `padfan.py`, `finroute.py`, `viaclean.py`, `gndtie.py`; `xpi_check.py` measures the result |
| DRC | KiCad 10, all severities, zones refilled: **0 errors, 0 unconnected, 0 schematic parity issues, 0 drill faults** (hole-to-hole, co-located holes and dangling vias are errors in `nova-xpi.kicad_pro`); only silkscreen warnings. `fab.py nova-xpi` refuses to write order files otherwise |
| Order files | `nova-xpi/jlcpcb/`: `nova-xpi-gerbers-drill.zip`, `bom_nova-box.csv`, `cpl_nova-box.csv` |

How it sits: J2 (underside) runs along the top edge over the XPI's header, pin 1 at the right end, odd row at the edge
toward the XPI's centre. The rest of the board overhangs downward, off the XPI, so nothing sits over its heatsink
(16.3 mm tall, right next to the header). J1 (12-pin Micro-Fit, car) and J3 (4-pin Micro-Fit, 12 V to the XPI) face
out of the bottom edge, mating faces flush with it. The DWM3001C is in the bottom-left corner with its antenna end at
the left edge; a rule area on all four copper layers keeps copper off the antenna and 10 mm beside it (Qorvo
DWM3001C data sheet 7.1). MH1/MH2 (M2.5, GND) are for case standoffs.

**Power** (lessons from the ROCK version, where 5 V ran as 1 mm tracks on inner 0.5 oz copper and a few thin power
segments cut the In1 plane): V12_RAW (J1 -> F1), V12_F (F1 -> Q1), V12 (Q1 -> C104/C101/C102 -> Q2, U101) and
V12_XPI (Q2 -> J3) are **F.Cu pours only** (outer 1 oz): no tracks, no vias, no layer change (J1 and J3 are
through-hole and land on the pours directly). Narrowest neck of each pour between its terminals, measured by
`xpi_check.py` (largest strip that still joins them after eroding the copper): V12_RAW 5.5 mm, V12_F 8.0 mm,
V12 Q1 -> Q2 4.1 mm and Q1 -> U101 2.3 mm (the tongue to the buck, which draws well under 0.1 A), V12_XPI Q2 -> J3
3.6 mm. IPC-2221 asks 0.9 mm for 3 A at 20 C rise on 1 oz outer copper. (The first layout's report said 2.4 mm
for V12_XPI; it was really about 1.1 to 1.9 mm, cut by C107 and stitching vias in the pour. C106/C107 now sit beside
J3, off the current path, and no GND via is placed inside another net's pour.) GND is the In1 plane plus the
F.Cu/In2/B.Cu pours: 29 of the 39 F.Cu GND pieces have two or more vias; the rest are under 2 mm2 or have no room
for a second via (the largest such is 12 mm2, by the CAN controllers).

**Q2 soft start.** A gate-source cap alone only delays turn-on; the output then rises in about 4 us and the XPI's
input caps pull V12 down (U101 and the supervisor sit on V12). Q2 now has a Miller cap, C116 47 nF/50 V, from the gate
(through R111 1k) to the drain: at the plateau the gate current is 8.3 V / 10k - 3.7 V / 100k = 0.79 mA, so
dV/dt = 17 V/ms, 0 to 12 V in about 0.7 ms. C105 (gate-source) is 1 uF so the 47 nF cannot pull the gate on when
12 V is first connected (Vgs about -0.5 V); turn-on delay about 4 ms, turn-off ramp about 15 ms.

**LMR36510 (U101) layout** per its data sheet, section 11: C118 100 nF/50 V 0.4 mm from VIN/PGND and C117
10 uF/50 V 1206 beside it, both on F.Cu straight across pins 2/3 and 1; C109 (BOOT) beside pins 7/8 and C108 (VCC)
beside pin 6, on F.Cu with no vias in their paths; L101 straight below the SW pin, C110/C111 (22 uF) beside it with
their GND ends on a local F.Cu GND pour that also joins PGND, the exposed pad and the input caps (five GND vias plus
the six under the IC); R107/R108 at the FB pin, the V5_AON sense line taken from L101's output pad and kept away
from SW. SW, BOOT, VCC and FB never leave F.Cu (5.5, 1.9, 1.9 and 2.4 mm of track). These tracks and vias are fixed
in `xpi_layout.py` (locked; the router keeps them).

**Mounting holes.** No track or via within 3.3 mm of either hole centre on any layer (the 0.5 mm ring vias of the
footprint tie the pads to GND), and no F.Cu pour within 4.1 mm of MH2: the nearest V12_XPI copper is 4.09 mm from
its centre, beyond a 6 mm washer (3.0 mm) or the corners of a 5 mm hex standoff (2.9 mm).

Order notes (JLCPCB): 4 layers, 1.6 mm, 1 oz outer / 0.5 oz inner, any finish, standard 0.3 mm vias (no via-in-pad
process needed, tented or not). Assembly on both sides (J2 is on the underside) or hand-solder J2. J1/J3 are
through-hole.

**Check before ordering:**
1. **J2 position and pin 1** against a real XPI-3576 (header position relative to its mounting holes, pin 1 corner).
   The add-on's MH1/MH2 are for the case, not the XPI's holes.
2. **Heatsink clearance, beside the header.** J2's SMD legs splay outward: the add-on's top edge is 1.9 mm past the
   header shroud toward the XPI's heatsink, about 11 mm above the XPI's PCB (the heatsink is 16.3 mm tall). Measure
   the gap from the XPI-3576 header shroud to its heatsink. Under about 2.5 mm, change J2 to a through-hole 2 x 20
   8.5 mm socket (pads on the contact rows) and move the top edge in to about 1.5 mm from the odd row (pull `J2_C`,
   `UWB_KEEPOUT` and `EDGE_BAND` in `xpi_layout.py` with it). Also check the case lid height over J1/J3 and C104.
3. **UWB.** The DWM3001C (C6796910) has no LCSC stock: consign it. Its body is 0.45 mm from the left edge and 2 mm
   from the bottom edge; Qorvo (data sheet 7.2) suggests about 1 cm from the edge for best ranging. Accepted as the
   free-space layout (antenna keep-out on all layers is clean); test ranging in the car, and if multipath error
   matters, move U502 10 mm in from the bottom edge.
4. **JLC placement preview.** `jlc_rot.py` matched every part pad by pad except two: Q1/Q2 (C400894) match with a
   0.43 mm pad offset, and **Y401-Y404 (40 MHz crystal C18209102) have no EasyEDA footprint**, so their rotation is a
   guess (`jlc_rot.py` OVERRIDE, 0 degrees). In the preview, crystal pads 1 and 3 must land on the CANx_OSC1/OSC2
   pads, not on the GND pads 2/4; a 90 degree error would stop all four CAN
   channels. If it is wrong, fix the C18209102 entry in OVERRIDE and rerun `jlc_rot.py` and `fab.py`.
5. **Stock.** Check every line in JLC's BOM matcher before ordering. U101 LMR36510ADDAR (C1858393, the only source of
   the always-on 3.3 V) showed only 20 in stock on 2026-12-08: reserve it or pre-order for more than 20 boards. Not
   confirmed either way: C400894 AOD4185, C408368 SMCJ28CA (alternate C438210, same part, about 4000 in stock),
   C165523 220 uF, C167971 FNR5040S220MT, C15771 PESD1CAN, C18209102 crystal.
6. **CAN pairs** are 0.2 mm tracks on the class rules, not length matched (fine at 5 Mbit/s over under 50 mm).
   SPI and CAN logic run partly on In2 (referenced to In1 across the 1.07 mm core and to the In2 GND pour); fine at
   these speeds.

Regenerate: `python3 tools/xpi_build.py` (schematic), `/usr/bin/python3 tools/xpi_layout.py` (placement, the fixed
buck copper and rule areas; wipes routing), `/usr/bin/python3 tools/xpi_route.py path/to/freerouting-1.9.0.jar`
(JDK 21 + Xvfb; GND fan-out, Freerouting, stitching, clean-up, then `xpi_check.py`; about 7 minutes). If a GND pad is
still cut off, `PCB=nova-xpi/nova-xpi.kicad_pcb /usr/bin/python3 tools/padvia.py REF PAD`. Then
`python3 tools/bom.py nova-xpi && /usr/bin/python3 tools/jlc_rot.py nova-xpi && /usr/bin/python3 tools/fab.py nova-xpi`.
