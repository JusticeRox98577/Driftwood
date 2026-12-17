# ICC Y-split adapter

A plug-in pass-through board for the ICC main connector (the two-bay Molex stAK50h hybrid, 56 circuits). The
car's two plugs go into a header on the board. A short hand-made pigtail with the two matching receptacles goes
on to the ICC. **Every circuit passes through 1:1**, so the ICC sees the factory wiring. Nothing has to be cut
or spliced in the car.

The board also taps a few circuits for Nova:

| Output | Connector | Carries |
| --- | --- | --- |
| J3 Nova Core power | Molex Micro-Fit 3.0 2x3, right angle (43045-0610), **the same part and pin-out as Nova Core J1** | KL30 through a 5 A blade fuse, ignition sense, ground |
| J6 Nova Core CAN | JST GH 11 (SM11B-GHS-TB), **the same part and pin-out as Nova Core J2** | **I-CAN1** (A9/A16) on pins 4/5, ground |
| J4 Video card 1 | JST GH 4 (SM04B-GHS-TB) | A28, the CID wake (cable #28), through a 0.5 A PTC, plus ground |
| J5 Video card 2 | JST GH 4 (SM04B-GHS-TB) | A27, the cluster wake, through a 0.5 A PTC, plus ground |

![Top render](docs/icc-adapter-top.png)

## Status

| Step | State |
| --- | --- |
| Schematic | `icc-adapter.kicad_sch` (sheet `adapter.kicad_sch`), 11 parts. ERC 0 violations |
| Layout | 67.6 x 60.9 mm, 2 layers, 1.6 mm FR4, **2 oz copper on both layers**. All SMD parts on the top side |
| Routing | **Done.** KiCad DRC (all severities, with schematic parity): **0 errors, 0 warnings, 0 unconnected, 0 parity issues** |
| JLC order files | `jlcpcb/`: `icc-adapter-gerbers-drill.zip` (+ `gerbers/`), `bom_icc-adapter.csv`, `cpl_icc-adapter.csv`. Also `bom/bom_icc-adapter.csv` |
| Tested on the car | **No.** Read [Risks](#risks-check-before-ordering) first |

## Board

* **Size:** 67.6 x 60.9 mm (7 mm wider than the first draft, to fit J6; front edge to rear edge 60.9 mm). The header shroud overhangs the front edge by
  1.75 mm, so the total depth is 62.6 mm. The tallest part is the header, about 20 mm. The tails stick out
  2.1 mm below.
* **Stack:** 2 layers, 1.6 mm FR4, 2 oz (70 um) copper outside, HASL or ENIG. The design rules are
  0.2 mm track / 0.2 mm space and 0.6/0.3 mm vias, which is within JLC's 2 oz limits. GND is poured on both
  layers and stitched with vias.
* **Front edge (top in the render):** J1 takes the car's two plugs. The silk arrow and "CAR PLUG IN" mark it.
  The bay A key 4 plug (black, 160014-0014) goes on the right and bay B key 1 (grey, 160014-0011) on the left,
  as seen from the component side.
* **Rear edge:** the pigtail holes in five rows. There are 4 cable-tie slots, one tie per bay.
* **Right edge:** J3 Micro-Fit, J6 GH 11 and J4 GH 4. J5 GH faces the rear edge.

### Header footprint (J1)

The footprint is from Molex sales drawing SD-160013-0001 rev A16, sheets 2 and 3.

* **Origin and pegs:** two locating pegs, Ø3.75 NPTH, 29.85 mm apart. The footprint origin sits midway
  between them.
* **Board edge:** 8.85 mm in front of the pegs. The shroud overhangs it.
* **Holes:** 42 x Ø1.10 for the 0.50 mm blades (pad 1.5 mm), and 16 x Ø1.30 for the 1.20 mm blades (pad 2.3 mm).
* **Blank position 7:** the drawing keeps the hole, but the housing has no terminal there. On the board it is
  an unplated Ø1.30 hole with no net.
* **Mirroring:** the drawing's plan view is a **bottom view**. The footprint is drawn from the top, so x is
  mirrored against the drawing. Looking into the mating face, bay A is on the left. The keying is in the
  plastic of the header and the plugs, not on the board.
* **Top silk:** the housing outline, the mating arrow, the bay, key and colour of each bay, and a pin-1
  triangle behind each bay pointing at circuit 1.
* **Bottom silk:** every circuit number next to its pin (where the tails are soldered and probed), and
  "BAY A/B (BOTTOM VIEW)".

## Pin map

The ICC's main harness plugs into the two bays of J1 (bay A and bay B). Pad `A1` is bay A circuit 1, and so on.
Circuits 1-8 are the 1.20 mm blades and 9-29 the 0.50 mm blades. Circuit 7 of each bay is the plastic blank.

Every position goes from J1 to the pigtail hole with the same name on J2, as a net named after the position. The
table lists only the circuits the adapter taps; everything else passes straight through untouched.

| Pos | Net | Signal | On the board |
| --- | --- | --- | --- |
| A1 | KL30 | Constant 12 V | **20 A copper**, both layers. Tap: F1 5 A blade fuse -> J3 1/2/3 |
| A5 | GND | ICC ground | **20 A copper**, both layers. Ground for every tap |
| A9 | A09_ICAN1_H | I-CAN1 high, 500 kbit/s | 120 ohm pair. Tap: J6 4, straight |
| A16 | A16_ICAN1_L | I-CAN1 low | 120 ohm pair. Tap: J6 5, straight |
| A10 | A10_KL15 | Ignition | Tap: R1 10k -> J3 5 (sense only) |
| A27 | A27_IDS_WAKE | Cluster wake | Tap: F3 0.5 A PTC -> J5 1 |
| A28 | A28_CID_WAKE | Centre display and touch bar wake | Tap: F2 0.5 A PTC -> J4 1 |

Check every pin against your own car before you plug anything in.

### Pigtail holes (J2)

* **Large positions (1-8):** Ø1.6 holes for 1.0 mm² FLRY-B. This matches the car's KL30 wire.
* **Small positions:** Ø1.0 holes for 0.35 mm² FLRY-B. This is the wire of the TAK50 L-grip terminal.
* **Labels:** each hole has its circuit number on the top silk.
* **Hole order:** the holes keep each bay's column order, so no track crosses another between the header and
  the pigtail.
* **Holes placed elsewhere:** three holes sit beside the header instead of in the block. **A5 (GND)** is to
  the right of its pin, so the 20 A bar is 6 mm long. **A9 and A16 (I-CAN1)** are next to D1, so the CAN tap
  stays short.

## Copper for 20 A (KL30 and GND)

IPC-2221 external-layer chart: I = 0.048 · ΔT^0.44 · A^0.725, with A in mil² and 2 oz = 2.76 mil. The 20 A is
split over the two layers.

| Path | Copper | ΔT at 20 A (10 A per layer) | ΔT at 15 A (ICC fuse) |
| --- | --- | --- | --- |
| KL30: A1 pin -> A1 hole (8 mm long) | 5.2 mm pour on **both** layers, plus a 2.6 mm track in it | **5.5 °C** | 2.9 °C |
| GND: A5 pin -> A5 hole (6 mm long) | 3.0 mm pour on **both** layers, joined to the GND floods around it | **13.5 °C** (pour only, worst case) | 7.0 °C |
| For comparison: one layer only | 9.2 mm wide | 10.3 °C | |
| KL30 -> fuse F1 | 1.5 mm, top | 8.7 °C at 5 A | |
| F1 -> J3 (KL30_F) | 1.0 mm top, 1.5 mm bottom under the CAN pair (3 + 3 vias) | 17 °C at the 5 A fuse rating, about 2 °C at a 2 A load | |

These are long-run figures. Both power runs are short, and they end in a 2.3 mm header pin and a 1.0 mm² wire,
which carry heat away, so the real rise is lower. The ICC's own fuse is 15 A, so 20 A is a margin, not
the working current.

## I-CAN1 tap

* **Pass-through:** A9/A16 header pins -> pigtail holes A9/A16. Nothing is in series and the board adds no
  termination.
* **The pair:** 0.5 mm tracks, 0.2 mm gap, on the top layer over the bottom GND pour. The autorouter was kept
  off the bottom under the pair. Edge-coupled microstrip, h = 1.5 mm, εr 4.5, t = 70 um: Z0 ≈ 106 ohm,
  **Zdiff ≈ 120 ohm**.
* **Stub on the board:** the stub runs from the pass-through up the corridor beside the header, along under
  J3 and down to J6 pins 4/5, coupled all the way. It is about **38 mm (H) / 41 mm (L)**, longer than the
  first draft's 15 mm because J6 sits lower on the right edge. At 500 kbit/s that is nothing (the bus rule of
  thumb is a stub under 0.3 m in total). D1 (PESD2CAN) sits 2 mm off the pigtail holes. The KL30_F feed and the
  ignition sense cross under the pair on the bottom layer, a 1.5 mm gap in its reference plane.
* **The lead's stub:** I-CAN1 is a bus and this lead is a stub on it. **Keep J6 -> Nova Core J2 under about
  0.25 m and twist pins 4/5 together** (about 1 twist per 25 mm). Do not fit termination on the Nova side for
  this channel.

## Cables

### J3 / J6 -> Nova Core (two straight leads, pin 1 to pin 1)

Each adapter connector is **the same part with the same pin-out** as the Nova Core connector it feeds, so both
leads are plain 1:1 cables with the same plug on each end. No Y-split, no re-pinning.

* **Power lead, J3 -> Nova Core J1:** Micro-Fit 3.0 2x3 receptacle **43025-0600** on both ends, all 6 wires,
  18 AWG (22 AWG is fine for pin 5). Ready-made: Molex's Micro-Fit 3.0 off-the-shelf dual-row female-to-female
  jumpers (245135 series, 6 circuits), or any 6-pin Micro-Fit jumper whose drawing shows pin 1 to pin 1.
  **It must be 1:1**, not one that swaps the rows. Check with a meter before plugging in.
* **CAN lead, J6 -> Nova Core J2:** JST GH 11 housing **GHR-11V-S** on both ends, pins 2-5 wired, 26 AWG, 4/5
  twisted. Ready-made "GH 1.25 mm 11-pin, same-direction" leads (both ends on the same side) are wired 1:1.
  Keep it under 0.25 m.

| Adapter | Pin | Net | Nova Core | Pin | Signal there |
| --- | --- | --- | --- | --- | --- |
| J3 | 1 | KL30_F (fused 5 A) | J1 | 1 | SW12_RAW, main 12 V |
| J3 | 2 | KL30_F | J1 | 2 | KL30_RAW, always-on 12 V |
| J3 | 3 | KL30_F | J1 | 3 | SW12_RAW (second pin) |
| J3 | 4 | GND | J1 | 4 | GND |
| J3 | 5 | IGN_SENSE (A10 via 10k) | J1 | 5 | WAKE_RAW (level detect) |
| J3 | 6 | GND | J1 | 6 | GND |
| J6 | 1 | not connected | J2 | 1 | HARN_12V (unused: Nova takes no power from it) |
| J6 | 2, 3 | GND | J2 | 2, 3 | GND (CAN reference) |
| J6 | 4 | A09_ICAN1_H | J2 | 4 | CAN1_H |
| J6 | 5 | A16_ICAN1_L | J2 | 5 | CAN1_L |
| J6 | 6-11 | not connected | J2 | 6-11 | CAN2-4 |

* **SW12 is constant here.** It is fused KL30, as in the earlier fuse-tap plan. The Nova Core supervisor
  switches the 5 V rail from the WAKE input (ignition), so the board is off when the car is off. A SuperNova
  uses KL30 for its always-on domain.

### J4 / J5 -> video cards (two straight GH 4 leads)

Each lead is a JST GH 4 housing **GHR-04V-S** at both ends, wired 1:1, 26 AWG, at most about 1 m long.

| Adapter | Pin | Net | Card | Card pin | Card signal |
| --- | --- | --- | --- | --- | --- |
| J4 | 1 | WAKE28_TAP (A28 via F2 0.5 A PTC) | **Video card 1** J4 | 1 | #28 wire (CID wake) |
| J4 | 2 | not connected | Video card 1 J4 | 2 | spare listen input |
| J4 | 3 | not connected | Video card 1 J4 | 3 | spare listen input |
| J4 | 4 | GND (A5) | Video card 1 J4 | 4 | the wire's own ICC ground |
| J5 | 1 | WAKE27_TAP (A27 via F3 0.5 A PTC) | **Video card 2** J4 | 1 | cluster wake |
| J5 | 2 | not connected | Video card 2 J4 | 2 | spare listen input |
| J5 | 3 | not connected | Video card 2 J4 | 3 | spare listen input |
| J5 | 4 | GND (A5) | Video card 2 J4 | 4 | the wire's own ICC ground |

* **What the card does:** each card listens on pin 1 through 100k. While Nova holds the screen, the card
  drives pin 1 to 12 V (up to about 0.2 A, current-limited on the card; see hw/README.md "Display wake
  output").
* **The adapter path:** a PTC (BSMD1206-050-30V) with no series resistor and no pull-down. Hold is 0.5 A and
  trip 1 A at 23 °C. Hold is still above 0.3 A at 60-70 °C, so a 0.2 A drive does not trip it. The drop is
  under 0.2 V at 0.2 A (0.85 ohm max).
* **On a short:** the PTC opens. The car's wake wire then still works, and the ICC is not loaded.

## Sourcing

Prices were checked 2026-12. DigiKey prices are for 1 piece unless noted; JLC prices are LCSC unit prices.

### On the board (JLC assembly, `jlcpcb/bom_icc-adapter.csv`)

| Ref | Part | LCSC | JLC stock | Unit |
| --- | --- | --- | --- | --- |
| J1 | Molex **160013-0641** header, 56 circuits, grey, bay A key 4 / bay B key 1, 2.10 mm tails (THT) | C17224360 | 26 | $3.58 |
| J3 | Molex 43045-0610 Micro-Fit 3.0 2x3 right angle SMD (as Nova Core J1) | C7545789 | in stock | ~$1.90 |
| J6 | JST SM11B-GHS-TB(LF)(SN) (as Nova Core J2) | C595172 | in stock | ~$0.60 |
| J4, J5 | JST SM04B-GHS-TB(LF)(SN) | C189895 | 49k | $0.31 |
| F1 | Littelfuse 01530008Z MINI blade holder (THT) | C206907 | 453 | $3.25 |
| F2, F3 | BHFUSE BSMD1206-050-30V PTC | C883126 | 70k | $0.06 |
| R1 | 10k 1206 | C17902 | 1.8M | $0.01 |
| D1 | Nexperia PESD2CAN,215 | C75176 | 35k | $0.08 |
| (by hand) | Littelfuse 0297005.WXNV 5 A MINI blade fuse | C151093 | 6.5k | $0.13 |

* **Parts per board:** about $10.
* **Per order:** JLC adds an extended-part fee for each of the 6 extended lines (about $3 each) and hand
  soldering for the 2 THT parts.
* **Header elsewhere:** DigiKey 1600130641 is $7.47 (1) or $6.23 (13), with 1,500 in stock and 28k at the
  factory.

### Pigtail (per adapter)

| Item | Part | Qty | Where, price, stock |
| --- | --- | --- | --- |
| Bay A receptacle | Molex **160014-0014** (key 4, black, with CPA) | 1 | DigiKey $1.33, 941; LCSC C916295 (58) |
| Bay B receptacle | Molex **160014-0011** (key 1, dark grey, with CPA) | 1 | DigiKey $1.33, 5,872; LCSC C916293 (360) |
| 0.50 mm terminals | Molex **2000963101** TAK50 female, L-grip, 0.35 mm², insulation 1.20-1.30 mm | 42 (+spares) | DigiKey $0.10 (1), $0.045 (10+), 40k; LCSC C6369912 |
| 1.20 mm terminals | **Aptiv OCS 1.2 female**: 35072391 (Sn, 0.35-0.5 mm²) or **35072393 (Sn, 0.8-1.0 mm²)**; Ag plated 35072403/35072405 | 14 (+spares) | Mostly on reels (MOQ about 7,000 at one distributor). RS sells Delphi Micro OCS 1.2 sockets in packs (RS 1250251 / 1250252), price not confirmed. JST MSA 1.2 is the other family the housing is made for |
| Wire | FLRY-B 1.0 mm² (large), 0.35 mm² (small) | about 150 mm each | |

* **0.50 mm alternative:** older Molex documents also list TE NanoMQS 0.50 terminals for this housing. The
  S-grip 0.13 mm² variant is 2000963201.
* **No TPA:** Molex lists no TPA for these receptacles. They have a CPA (connector position assurance) on the
  lever.

### Tools

| Tool | Part | Price | Stock |
| --- | --- | --- | --- |
| Crimp, TAK50 L-grip (2000963101) | Molex **2133092100** hand crimp tool | **$567.86** (DigiKey) | 10 |
| Crimp, TAK50 S-grip (2000963201) | Molex 2133092000 | | |
| Terminal extraction | Molex **2002220100** | $128.21 (DigiKey) | 0, about 5 due 2027-01-05 |
| Crimp, OCS 1.2 | Aptiv applicator or hand tool, or Rennsteig's OCS crimp insert | about $500-1,000 (not confirmed) | |

* **Total tool cost:** about $700 for the small terminals and the extraction tool, plus $500-1,000 for an
  OCS 1.2 tool.
* **Cheaper option:** buy the 1.2 mm positions as pre-crimped leads, or have a harness shop crimp the pigtail.
  It is 14 large and 42 small crimps per adapter.

## Assembly

1. **JLC** fits all parts on the top side: SMD, plus J1 and F1 hand-soldered. In JLC's preview check the
   following:
   * **J1:** it has no EasyEDA footprint. The two pegs and the pin field must sit on our drill pattern, with
     the shroud overhanging the front edge.
   * **D1:** pin 3 (the common) points to the right, towards R1.
   * **J3 and J6:** both mating faces are at the right edge.
2. **Crimp the pigtail.** Strip and crimp 1.0 mm² FLRY-B on the OCS 1.2 terminals (circuits 1-6 and 8 of each
   bay) and 0.35 mm² FLRY-B on the TAK50 terminals (9-29). Insert each terminal into **the cavity with the
   same number** of the matching receptacle: bay A into 160014-0014 (black) and bay B into 160014-0011
   (grey). Leave cavity 7 empty. Close the CPA.
3. **Solder the free ends** into J2's holes from the top, each into the hole with the same label (`A1` ...
   `B29`). Check against the bottom silk of J1 before soldering. The holes for **A5, A9 and A16** are beside the
   header, not in the block.
4. **Tie the bundle** through the four slots with two 2.5 mm ties, one per bay.
5. Fit the 5 A MINI blade fuse in F1.
6. **Optional:** coat the solder side, or fit the board in heat-shrink or a printed shell. It lives behind the
   ICC.

## Test before the car

1. **Continuity, every circuit.** Ring header pin -> pigtail cavity with the same number, both bays (56 - 2
   blanks = 54). Ring each cavity against its neighbours (no shorts). A wiring error shows up as a wrong pair.
2. **Isolation.** Ring KL30 (A1) to GND (A5): open. Every signal to GND: open, except through the taps
   (A10 -> 10k, A27/A28 -> PTC -> GH pin 1, then open).
3. **Taps.**
   * **R1:** A10 to J3-5 reads 10k.
   * **PTCs:** A28 to J4-1 and A27 to J5-1 each read under 1 ohm.
   * **Fuse:** A1 to J3-1/2/3 reads near 0 ohm with the fuse fitted.
   * **CAN:** A9 to J6-4 and A16 to J6-5 read 0 ohm. A9 to A16 reads open: D1 is two TVS to GND.
4. **Bench power.** Feed 13.5 V on A1 with ground on A5, current-limited at 1 A. Check:
   * J3-1/2/3 read 13.5 V.
   * Pull 5 A briefly from J3-1 (electronic load) and the fuse holds.
   * Short J4-1 to GND through 1 ohm and the PTC trips and then recovers.
5. **High current (optional).** Run 15 A A1 -> A1 hole and back A5 hole -> A5 for 10 minutes. The board rises
   less than 10 °C above ambient (thermocouple or IR on the bars).
6. **In the car.**
   * With the ignition off, unplug the ICC's plugs, fit the adapter between them, and plug the pigtail into
     the ICC.
   * **Before connecting Nova, verify the numbering:** KL30 on A1 is 12 V with the ignition off. A10 is 12 V
     only with the ignition on. A27/A28 pulse when the screens wake. A9/A16 show about 2.5 V CAN activity at
     500 kbit/s.
   * Then the ICC must boot and work as before: speakers, mics, cluster, screen.

## Risks (check before ordering)

1. **Header variant (grey 0641).** 160013-0641 is the key 4 / key 1 variant that mates with the car's
   160014-0014 and 160014-0011 receptacles. It is **grey**, and the ICC's own header may be a different colour.
   Keys 2 and 3 (160013-4623) would not mate. Look at the ICC header, or at the plugs' key ribs, before
   ordering.
2. **Blank position.** The design assumes circuit 7 of each bay is the blank (the Molex drawing). If the car's
   plug has a terminal in 7 it has nowhere to go: check the plugs' cavity 7.
3. **Numbering and bay sides are not verified on the car.**
   * The Molex drawing has bay A (key 4) on the **left** in the face view.
   * The pin map follows the drawing: circuit numbers per bay.
   * Check A1 = 12 V and A5 = ground on the car (step 6 of the test) before anything is plugged into J3-J6.
4. **1.2 mm terminals.** Molex does not make a 1.2 mm terminal for this housing. Aptiv OCS 1.2 (or JST MSA 1.2)
   are the families named for it, and they are hard to buy in small quantities. Get samples and check the fit
   and retention in 160014 before crimping 14 per adapter.
5. **Footprint from a drawing.** J1's footprint is drawn from SD-160013-0001 A16 and has not been tested with
   a part. Before ordering:
   * Print the top copper 1:1 and set a header on it: pegs, 1.10/1.30 holes, tails.
   * The order of the small columns in bay B (3.74/5.73/7.74/...) and bay A (2.00 mm) is from the drawing's
     dimensions.
   * Mirroring (bottom view on the drawing) is the most likely mistake: check that A1 ends up on the right,
     seen from the top.
6. **Terminal rating.** The 20 A copper is not the limit. The 1.2 mm terminal and the 1.0 mm² wire are about
   15 A parts, which matches the ICC's 15 A fuse.
7. **I-CAN1 stub and transmit.** The board stub is 16 mm, but the lead to the Nova Core adds about 0.3 m. Keep
   it twisted and short. The Nova Core's CH1 can transmit on the ICC's bus: keep it listen-only in firmware
   until the frames are known.
8. **SW12 from KL30.** The Nova Core's main input is fed from constant KL30 here (fused 5 A). The supervisor's
   WAKE (ignition) gates it, but anything on SW12 that is not gated draws from the battery with the car off.
9. **PTC hold when hot.** It is 0.5 A at 23 °C and roughly 0.3 A at 70 °C. It must not trip on the card's
   0.2 A drive: check behind the dash in summer.
10. **No 3D model** for J1 (the render shows only its pads), and none for the fuse holder.

## Files and regeneration

| File | What |
| --- | --- |
| `icc_common.py` | Pin map, header and pigtail geometry, functions, the lead table |
| `icc_footprints.py` | Writes `icc.pretty` (J1 header, J2 pigtail holes, F1 fuse holder, tie slots). `/usr/bin/python3` (pcbnew) |
| `icc_design.py` | Schematic, `icc.kicad_sym`, library tables, `parts.json` (uses `../tools/gen.py`, read only) |
| `icc_layout.py` | Board: outline, rules and net classes, placement, the hand-drawn 20 A and I-CAN1 copper, pours |
| `icc_route.py` | Freerouting around the hand copper, SES import, GND stitching vias, clean-up |
| `icc_fab.py` | DRC gate (0 errors, 0 warnings, 0 unconnected, 0 parity) and the JLC files. `--place` refreshes `jlc_place.json` |

```
/usr/bin/python3 icc_footprints.py
python3 icc_design.py
/usr/bin/python3 icc_layout.py
WORK=/tmp/icc-route FR_JAR=/path/to/freerouting-2.5.jar /usr/bin/python3 icc_route.py all
python3 icc_fab.py
```

* **Routing is not repeatable:** Freerouting's result depends on the clearance margin. `icc_route.py all`
  tries several margins and keeps the first fully clean board. The committed board used a margin of 0.01 mm.
