# SuperNova printed case

A two-part plastic box (base + lid) for the SuperNova: the Nova Core board, its compute module with a heatsink, the modem, and two video cards (J11 and, since 2026-12-02, J13 on the board's right-hand extension; see "Second video card").
It is made for the Flashforge Creator 5 Pro with a 0.4 mm nozzle, in PA6-GF (glass-filled nylon).
The rear wall has an **expansion port** for the Nova Core's gold fingers. An **extension section** bolts on there and holds one add-on board. Sections can be chained. See "Expansion port and extension section".
There is also an aluminium case, `supernova_aluminium.py`. It uses the same board model, `supernova_board.py`. It has no expansion port (see the end of this file).

**Status: drawn and checked by the script only. Nothing has been printed and no real board has been put in it.** Read "What is estimated" and "Not checked yet" before you trust a dimension.

## Files

| File | What it is |
|---|---|
| `supernova_board.py` | Model of everything inside the case: both boards, tall parts, module, heatsink, modem, mated plugs. Also the fit check, the STL / 3MF writers and the picture maker. Shared with the aluminium case. |
| `supernova_plastic.py` | Draws this case. All numbers are at the top. |
| `supernova-plastic-base.stl` | Base, as printed (open side up). |
| `supernova-plastic-lid.stl` | Lid, as printed (top face on the bed). |
| `supernova-plastic-lid-inlay.stl` | The labels, as a second body for a second colour. Same origin as the lid file. |
| `supernova-plastic-port-cover.stl` | Blanking cover for the expansion port, as printed (top edge down). Always needed: it closes the last port. |
| `supernova-plastic-ext-base.stl`, `-ext-lid.stl` | Extension section for one add-on board, as printed. Only needed with an add-on board. |
| `supernova-plastic-fan-bridge.stl` | Optional frame for the fallback fan. |
| `supernova-plastic-tpu-*.stl` | Optional soft parts: two cable grommets (`-grommet-tap`, `-grommet-gnss`), a dust plug for the DIP window. |
| `supernova-test-fit-core.stl`, `-card.stl` | Dummy boards to print first, before real boards exist. |
| `supernova-plastic-all.3mf` | All of the above in one file, as named objects. Open it in Orca-Flashforge or OrcaSlicer. |
| `preview-*.png` | Pictures. |
| `supernova-pla-*.stl`, `supernova-pla-all.3mf`, `preview-pla-*.png` | **PLA test print** with a 40 mm heatsink straight on the chip. See "PLA test print (direct heatsink)". |

Run `python3 supernova_plastic.py` in this folder to rebuild everything (about 25 seconds). It needs `manifold3d`, `numpy` and `matplotlib`.
Add `--no-previews` to skip the pictures (5 seconds).
Run `python3 supernova_plastic.py --pla` for the PLA test print. It writes only `supernova-pla-*` and `preview-pla-*` files.
The script ends with `FIT: PASS` or `FIT: FAIL`. On FAIL it lists what collides, and exits with an error.

The 3MF holds five plates side by side, 280 mm apart, because base and lid do not fit one 256 x 256 plate together:
plate 1 = base, plate 2 = lid + inlay, plate 3 = dummy boards, plate 4 = extension base + extension lid, plate 5 = port cover + fan bridge + TPU parts.
It is a plain 3MF with no slicer settings. If your slicer re-arranges the objects on import, keep `lid` and `lid-inlay` together: they must stay exactly on top of each other.

## Sizes

| | mm |
|---|---|
| Body | 211.8 x 163.8 x 29.2 (133.8 wide before the second card, 2026-12-02) |
| Width over the screw bosses | 229.8 |
| Extension section | 106.0 long, same width and height. Case + one section: 269.8 long |
| Width over the mounting ears | 235.8 |
| Length with the front tie bar | 169.3 |
| Height with the heatsink (fins stand 9.1 above the lid) | 38.3 |
| HSD connectors stick out of the right wall by | 6.0 (the mated cable plugs reach about 29 mm from the wall, estimate) |
| Wall 2.22, floor 2.0, lid 2.4 | |
| Printed volume | base 115 cm3, lid 80 cm3, fan bridge 12 cm3, port cover 5 cm3, extension base 76 cm3, extension lid 57 cm3 |

Words used below: **front** = the edge with 12 V, USB-C, the car harness, the car USB-C port and the CarPlay USB-A port. **Rear** = the module end. **Right** = the side with the two HSD video connectors.

## How it works

- **Board.** The Nova Core sits on six standoffs at its six M3 holes (MH5/MH6 on the right-hand extension are tied to the right wall), screwed into brass heat-set inserts (threaded brass sleeves pressed into the plastic with a soldering iron). The board is 6.0 mm above the floor.
- **Video card.** The Nova Core has no posts under the card, and each HSD plug needs about 30 N (3 kg) of push to click in. So the card is held from the lid: three brass M2.5 standoffs are screwed to the card, the lid has three short bosses that land on them, and three screws go in from the lid top. The push on the plugs then goes into the lid, not into the fine-pitch connector between the boards.
- **Cooling.** The module carries the standard SMARC aluminium plate (82 x 42 x 3) and a finned heatsink (about 62 x 40 x 20). Both are bought parts. The heatsink stands in a window in the lid with a 1.5 mm air gap all round. The lid never touches it. Vent slots: 13 at the front (660 mm2) let air in. 23 in the rear wall and 3 in the side walls near the rear (1319 mm2) let it out. The expansion port took 11 slots out of the rear wall; the side slots make up for them. The research note asked for at least 600 mm2 each.
- **Fallback fan.** If the passive heatsink is not enough, a printed bridge bolts to four inserts in the lid and holds a 40 mm fan over the fins on four M3 inserts on the usual 32 x 32 pattern. The bosses could not be part of the lid itself: they have to sit over the heatsink, above the fin tips. The fan plugs into J1101 on the Nova Core (JST PH 2, switched 12 V behind a PTC, see `hw/README.md`, Fan header): its lead goes down through the 1.5 mm gap between heatsink and window at the heatsink's front-right corner, over the plate edge, to the header beside the end of the M.2 socket. The board model has the header (6.6 mm), the mated plug (10 mm, estimate) and room for the wires.
- **Openings.** See the table below.
- **Antennas.** Plastic lets radio through. The lid has five shallow flat pads inside for stick-on flex antennas. There are six closed SMA holes for people who want outside antennas, and a slot for the GNSS antenna lead. A SuperNova has six antenna leads in total.
- **Mounting.** Four ears with a zip-tie slot and a screw hole each. Two marked areas on the underside for foam tape. Three tie bars next to the cable exits. All outside corners are rounded.
- **Labels.** Real geometry in the lid top, 0.4 mm deep: POWER 12V, SERVICE, CAR, CAR USB, CARPLAY, ICC, DISPLAY, GNSS, TAP, EXPANSION, the DIP legend, SUPERNOVA and OCEAN LIVE. Side labels read from the side their port is on.

### Openings

| Opening | Where | Size (mm) | Sized from | Clearance |
|---|---|---|---|---|
| 12 V (Micro-Fit, 6 pins) | front | 14.2 wide, 13.4 high | header 12.65 wide, 10.29 high with plug | 0.78 each side, 2.5 above for a fingertip on the latch |
| USB-C service | front | 13.55 wide, 9.25 high | largest allowed USB-C plug, 12.35 x 6.5 | 0.6 each side and below, more above |
| Car harness (JST GH, 11 pins) | front | 18.2 wide, 8.6 high, bevelled outside | plug 15.0 wide, 4.35 high | 1.6 each side, 3.65 above for the latch |
| Car USB-C (J1301, device port to the car) | front, x 126.2 to 139.8 | 13.55 wide, 9.25 high | same largest USB-C plug as SERVICE | as SERVICE. MH2's standoff tie stops 1.05 short of the plug |
| CarPlay USB-A (J1302) | front, x 139.4 to 157.6 | 18.2 wide, 13.3 high | USB-A plug overmold 17 x 8 (estimate: the standard sets no limit) | 0.6 each side and below, 4.7 above so the 45 degree corners clear the plug by 0.49. It runs into the car USB-C opening: one opening 31 wide |
| ICC and DISPLAY (HSD) | right | two slots 14.5 wide, open to the top | housing 12.0 wide, cable plug 12.4 (estimate) | housing: 0.6 on the front side, 1.9 on the rear side. Plug: 0.4 and 1.7. The rear side is longer so the board can go in and out with the card on |
| Tap lead (cable #28 and its ground) | left, opposite the card's tap connector J4 | slot 7 wide, open to the top | 4-pin GH plug 6.25 wide must pass | TPU grommet with a 3.0 hole |
| Card 2 ICC and DISPLAY (HSD) | right, near the rear (y 10 and 42) | two slots, as card 1's | as card 1's | card 2's housings pass through the wall; card 1's cable plugs now sit inside the case and their cables leave through two slots in the right wall |
| Card 2 tap lead | rear wall, x 118.75 | slot 7 wide, open to the top | as the card 1 tap | |
| GNSS antenna lead | right, near the front | slot 7 wide, open to the top | U.FL plug must pass | TPU grommet with a 2.5 hole |
| DIP switch | lid | window 12 x 9 with guide walls | switch body 5.4 x 6.7 | work the sliders with a pen tip; optional TPU dust plug |
| Status LEDs | lid | four 3 mm holes with sight tubes | card 1 LED, card 2 LED, status LED, modem LED | |
| RECOVERY button | lid | 2.5 mm pin hole | | use a straightened paper clip, service only |
| SMA (6) | rear wall 2, left wall 4 | 6.6 mm, closed by a 0.5 mm skin | 1/4-36 SMA thread | cut the skin out of the ones you use |
| Expansion port | rear wall, x 12.5 to 53.5 | slot 41 wide, from 5.3 below the board top to the wall top | socket housing 39.0 x 7.3 (Samtec catalog) | 1.0 each side, 0.85 below. Closed by the port cover |

The top corners of the five front openings are cut at 45 degrees so the printer never has to bridge more than 9 mm.
The 12 V header pokes about 1 mm into its opening. The car harness plug ends inside the wall; the bevel is there so fingers or tweezers can reach it.
Both HSD ports take the same plug. **ICC and DISPLAY can be swapped by mistake. Read the labels.**

### DIP switch

DIP 4 is the hardware "takeover off" switch for the customer, so it must be reachable without opening the case.
The legend on the lid says: 1 COAX, 2 20M, 3 SINGLE, 4 TAKEOVER OFF. All off is the normal setting. The switch is read at power-up.
The legend does not show which way is ON, because that could not be read from the board files. Check it on the first real card and add an arrow.

## Expansion port and extension section

The Nova Core has 64 gold fingers on a tongue at its rear edge. An add-on board plugs onto them with a card-edge socket. **The shape is PCI Express x4. The pinout is not.** Never plug a PC card in. The pin list is in `hw/README.md`.

Pictures: `preview-expansion-port.png`, `preview-port-cover.png`, `preview-extension-open.png`, `preview-extension-closed.png`, `preview-extension-parts.png`.

### The port and its cover

- The port is a slot in the rear wall, 41 mm wide, open to the top of the wall. The tongue ends 1.5 mm before the wall.
- The **port cover** closes it. It has a flange outside, a web that fills the slot, and a bar and two legs inside. It keeps fingers and dust off the gold pads. The gold pads are 1.3 mm from it.
- To fit it: put the board in first. Then push the cover down into the slot from above. Then fit the lid. The lid holds the cover down. There is no screw.
- To take it out: take the lid off and pull the cover up.
- The lid lip is cut away over the port, so the cover reaches up to the lid.

### The extension section

- It is a second, shorter case: a base (floor, two side walls, rear wall) and a lid. Its front is open. It butts against the rear wall of the case.
- Its rear wall is the same as the case's rear wall: same port, same vent slots, same three SMA knock-outs, same corner blocks with inserts. So a second section bolts onto the first, and so on. The one port cover moves to the last rear wall.
- **Bay inside: 129.4 wide, 103.8 long, 24.8 high** (floor to lid). Section length: 106.0. Change `EXT_LEN` in the script for another length. One part must stay under 250 mm, so a section can be up to about 240 long.
- **The joint.** The case has a square block on each rear corner with two M3 inserts in its rear face. The section has a lug on each front corner. Four M3 x 12 screws go through the lugs into the inserts, two per side, 14 mm apart in height. The screws lie flat, so tighten them with a hex key from behind. There is 20 mm of free room behind each head.
- The section has four standoffs with M3 inserts for the add-on board, four bosses for its lid screws, and one mounting ear on each side.
- Air: the case's rear slots and the open port blow into the bay. The bay has 16 slots of its own (812 mm2).

### Add-on board: what the section expects

Nobody has designed an add-on board yet. These numbers are my proposal. They are in `supernova_plastic.py` (`ADDON_*`) and `supernova_board.py` (`ADDON_*`, `EXP_*`).

| | mm |
|---|---|
| Board | 1.6 thick, in the same plane as the Nova Core, on 6.0 standoffs |
| Socket | Samtec PCIE-064-02-F-D-EMS2 on the add-on's front edge (edge mount) |
| Neck | the add-on is at most 39 wide (x 13.5 to 52.5) where it carries the socket. The case's rear wall stays, and only the port lets it through |
| Full width | up to 126, starting 6.0 behind the Nova Core's rear edge |
| Length of the full-width part | up to 100 (`EXT_LEN` minus 6) |
| Holes | four M3, 4 in from each side, 8 behind the front edge and 4 before the rear edge. Make them slots 3.2 x 4.4 along the length: the printed parts can be 0.5 off over this distance |
| Parts on top | up to 13 high. Only 4 high in the corner x 84 to 124.5, last 16 mm, if the section's SMA holes are used |
| Parts underneath | up to 3.5 |
| Tongue for the next board | optional, same place and shape as on the Nova Core, at the rear edge |

### Fitting an add-on board

1. Take the lid and the port cover off the case.
2. Press four M3 inserts into the two rear corner blocks of the case, from behind. Press the inserts into the section: 4 standoffs, 4 lid bosses, and 4 in its rear blocks if another section follows.
3. **Short add-on (9 mm or more free behind it):** bolt the section's base to the case first. Lay the add-on in the bay, 9 mm back. Slide it forward onto the tongue until it stops.
4. **Full-length add-on, or one with its own tongue:** it cannot slide back far enough inside the bay. Plug it onto the tongue first and hold it level. Then lift the rear of the case a little, bring the section's base straight up from below, and bolt it to the case. It cannot go on from behind: its rear wall would have to pass through the board. I have only reasoned this out, not tried it.
5. Fit the four M3 x 6 screws through the add-on into its standoffs. Do not pull the board sideways with them.
6. Push the port cover into the section's rear wall. Fit both lids. The section's lid takes four M3 x 10 countersunk screws.

With a section fitted, do not put SMA connectors in the case's own rear wall: they would stick into the bay over the add-on board. Cut those three skins out, pass the antenna leads through the holes, and use the SMA holes in the section's rear wall.
The two Wi-Fi leads leave the module right above the socket. Lay them over it, not under it.

## Parts to buy

| Qty | Part | Notes |
|---|---|---|
| 12 | M3 heat-set insert, 5.7 long, 4.6 outside diameter | 6 board standoffs, 6 lid bosses. Add 8 for the fan bridge. Add 4 for the rear corner blocks if a section is fitted. |
| per section | 8 to 12 M3 inserts, 4 x M3 x 12 pan or socket head, 4 x M3 x 6 pan head, 4 x M3 x 10 countersunk | inserts: 4 standoffs, 4 lid bosses, 4 more if another section follows. Screws: joint, add-on board, lid |
| 6 | M3 x 6 pan head screw | board to standoffs |
| 6 | M3 x 10 countersunk screw | lid |
| 6 | M2.5 x 10 hex standoff, female-female, brass, 5 mm across flats | on the video cards (3 each) |
| 6 | M2.5 x 4 screw with a very flat ("wafer") head, head 1.0 mm high or less, 5.0 diameter or less | from under the card into the standoffs |
| 6 | M2.5 x 8 pan head screw | from the lid top into the standoffs |
| 1 | Aluminium plate 82 x 42 x 3, four 2.7 mm holes on 74 x 34 | SMARC-standard heat spreader. Laser-cut 5052 or 6061. |
| 4 + 4 | M2.5 x 3 plain spacer (5 mm outside or less) and M2.5 x 10 screw | plate to the module and into the nuts on the Nova Core |
| 1 | Finned heatsink about 62 x 40 x 20, black anodised | 63.2 x 42 is the largest that clears the plate screws. No vendor part number was verified. |
| 1 | Thermal adhesive tape, 62 x 40 | heatsink to plate |
| 1 | Thermal pad 20 x 20 x 2.0, 6 W/mK or better | between the RK3568 chip and the plate. Choose the thickness after measuring the chip height. |
| 5 | Stick-on flex antenna | 2 x Wi-Fi/Bluetooth 2.4/5 GHz (U.FL), 1 x LTE-M (U.FL), 2 x LTE for the modem (plug type on the modem is probably MHF4, not confirmed). Choose types made for sticking on plastic. |
| 1 | Active GNSS patch antenna with a thin lead | sits outside the case where it sees the sky |
| optional | SMA bulkhead to U.FL pigtails | one per outside antenna |
| optional | Fan 40 x 40 x 10, **12 V**, 2-wire lead with a JST PHR-2 plug (about 60 mm of lead or more); 4 x M3 x 20 countersunk; 4 x M3 x 14 | fan bridge. Plugs into J1101 on the Nova Core (switched 12 V, PTC 0.2 A hold): red to pin 1. Runs while the car is awake. Pick a fan that takes 0.1 A or less. |
| a few | Zip ties up to 4.8 mm, foam tape 100 x 20, felt | mounting and rattle |

Antenna pads inside the lid (width x length): LTE-M 20 x 90, Wi-Fi 1 10 x 46, LTE main 68 x 23, LTE diversity 28.5 x 50, Wi-Fi 2 40 x 11. Keep antennas at least 10 mm from the heatsink.

## Assembly, in this order

1. **Inserts.** Press the M3 inserts in with a soldering iron: 6 in the standoffs, 6 in the outside bosses of the base. Let them cool. For the fan option also 4 in the lid top and 4 in the bridge.
2. **Module, on the bench.** Push the SMARC module into its connector at an angle and swing it down. Plug the two Wi-Fi antenna leads onto the module now; they end up under the plate. Put the thermal pad on the big chip. Put the four spacers on the module's corner holes, the plate on top, and fix it with the four M2.5 x 10 screws. Stick the heatsink on the plate, centred.
3. **Modem and SIMs.** Fit the M.2 modem and its screw. Fit both SIM cards now. They cannot be reached once the lid is on.
4. **Board into the base.** The port cover must be out. Set the board down flat about 1.5 mm toward the rear (the gold-finger tongue goes into the open port), then slide it forward until the 12 V connector sits in its opening and the four holes line up. Fix it with six M3 x 6 screws. Do not touch the gold fingers. Then push the port cover down into its slot. The move works between 1.0 and 1.9 mm back; the 12 V connector needs the first 1.0.
5. **Standoffs on the cards.** Screw three brass standoffs to the top of each video card, with the wafer-head screws from underneath.
6. **Card onto the board.** Plug the tap lead (cable #28) into the card first. Then press the card straight down onto the board connector while you watch it. The two HSD housings drop into their slots in the right wall. The slots also stop you from fitting the card turned round (the connector itself would allow that). Then card 2 onto J13 the same way: its tap lead goes out through the rear-wall slot, its HSD housings into the two rear slots of the right wall. Plug card 1's two HSD cables in and lay them into their right-wall slots.
7. **Antennas.** Stick the flex antennas on the pads inside the lid and plug their leads in. Lay the GNSS lead and the tap lead into their slots, with the grommets if you use them.
8. **Lid.** Check that the port cover is in. Lower the lid. Check that it sits on the walls all round and that its six card bosses touch the standoffs. If there is a gap at a boss, put an M2.5 washer there; do not pull the card up with the screw. Fit the six M3 x 10 lid screws, then the six M2.5 x 8 card screws. The first time, each card screw has to break through one thin printed layer at the bottom of its recess.
9. **Finish.** Set the DIP switch. Tie the car harness, the tap lead and the GNSS lead to their tie bars.

To open it later: take out the six card screws and the six lid screws. The card stays on the board, so the board-to-board connector is not unplugged (it is only rated for 30 plug cycles). If the board itself has to come out, leave the card on: unplug the cables, pull the port cover up and out, take out the six board screws, slide the board 1.5 mm toward the rear and lift it flat. It goes back in the same way as in step 4. The two HSD slots are 1.3 mm longer toward the rear for this.

## Printing on the Creator 5 Pro

**The cases are printed in PA6-GF (glass-filled nylon), black.** `MATERIAL = "PA6-GF"` in the script. Glass fibre lets radio through. It needs a hardened nozzle.
I have not printed PA6-GF on this printer. The PA6-GF column below is from memory, not from a data sheet: check the spool's own sheet. Nylon takes up water, so dry it well and print from a dry box.
An earlier version of this file recommended PC-FR (flame-retardant polycarbonate). It keeps its shape to about 105 to 116 C. The heatsink can reach 60 to 90 C and a parked car 70 to 85 C. PA6-GF is not flame-retardant unless the spool says so. Decide if that matters for a box behind the trim.
Other choices: glass-filled ASA (ASA-GF). Plain ASA (about 96 to 100 C) is the minimum.
**Do not use PLA or PETG in the car.** They soften below the temperature of a parked car. PLA is fine for the dummy boards, for a first look, and for the bench test print described in "PLA test print (direct heatsink)".
**Never use carbon-fibre or "ESD" filament for this case.** It blocks the antennas.

| Setting | PA6-GF (from memory) | PC-FR | ASA-GF |
|---|---|---|---|
| Nozzle | 280 to 300 C, hardened steel | 270 to 290 C, as the spool says | 270 C |
| Bed | 80 to 100 C | 115 to 120 C | 110 C |
| Chamber | 50 to 60 C | 65 C, preheat 30 to 50 min | 60 C |
| Part fan | 0 to 30 % | 0 to 20 % | 40 % at most |
| Drying | 80 C for 8 to 12 h, print from a dry box | 80 C for 8 h, print from a dry box | 80 C for 4 to 8 h |
| Plate | textured PEI with glue stick | textured PEI with glue stick, 8 to 10 mm brim | textured PEI with glue stick |
| Insert hole in the script (`MATERIAL`) | 4.2 (`"PA6-GF"`, same as other glass-filled) | 4.1 | 4.2 (`"GF"`); plain ASA 4.0 |

Flashforge ships no PC profile for this printer. Start from the ASA profile. The PC values above are estimates, so print the base first and watch for warping at the corners.

- Layer 0.2 mm. Line widths 0.42 outer, 0.45 inner (the shipped default). Use 5 walls: the 2.22 mm walls are then solid.
- **Shrink.** Set the filament's "Shrinkage (XY)" in the slicer: start at 99.4 % for PC, 99.5 % for ASA, and correct it with a 100 mm test bar. Without this the case comes out up to 1 mm short and the board holes will not line up.
- **Orientation.** Base: open side up. Lid: top face down. Fan bridge: top face down. Port cover: top edge down (it stands on its long top edge, 45 x 5 mm, 24 high; use a brim). Extension base: open side up. Extension lid: top face down. The STL files are already turned this way.
- **Supports: none**, also for the port cover and the extension section. The expansion port is open to the wall top. The joint's insert and screw holes are round holes lying on their side (4.2 and 3.5 mm). Things that make this work: 45 degree cuts on the opening tops, tie bars with a 45 degree underside, HSD and cable slots open to the top, a stepped 0.6 / 0.8 mm chamfer on the faces that lie on the bed, and one sacrificial layer under the three card-screw recesses.
- **Two colours.** Give `lid-inlay` a second toolhead with the same kind of plastic in another colour. The text is in the first two layers only, so there are only a few tool changes. Leave the prime tower on. If you print one colour, just leave the inlay object out: the labels are then engraved 0.4 mm deep.
- **TPU parts** (95A): print them on their own, with the chamber heater off and the top cover removed. Flashforge forbids TPU in a hot chamber, so they cannot be printed in place on PC or ASA. Flange down, no supports. They are optional.
- **Inserts.** Iron at about 270 to 290 C for PC. Print a small test piece with 4.0 / 4.1 / 4.2 holes first.

## PLA test print (direct heatsink)

A variant for the first test prints on the owner's Creator 5 Pro. **Production stays PA6-GF with the plate and the 62 x 40 heatsink.** Nothing in the production files changes.

Build it with `python3 supernova_plastic.py --pla`. The script ends with `FIT: PASS` or `FIT: FAIL`, like the production run. The switches behind it are `MATERIAL = "PLA"` and `COOLING = "direct40"` at the top of the script (`--material=` and `--cooling=` set them one by one).

> **PLA softens at about 55 to 60 C.** This case is for the bench and for short drives with someone watching it. Never leave it in a parked car, on the dashboard or in the sun: the inside of a parked car reaches 70 to 85 C and the case will sag. Keep the air round the case below 50 C. The lid says so ("PLA TEST PRINT / KEEP BELOW 50 C").

### What is different from production

| | Production | PLA test print |
|---|---|---|
| Material | PA6-GF | PLA. Insert hole 4.0 instead of 4.2 |
| On the chip | thermal pad, plate 82 x 42 x 3 on spacers, heatsink 62 x 40 x 20 on the plate | thermal tape 0.25, heatsink 40 x 40 x 20 straight on the RK3568. No plate, no pad, no spacers |
| Module screws | 4 x M2.5 x 10 through plate and spacers | 4 x M2.5 x 4 pan head straight into the module's corner holes (same 1.3 mm past the nut) |
| Lid window | 65 x 43, 1.5 air gap | 46 x 46, 3.0 air gap (see "Measure first") |
| Fan | optional, on a bridge (underside 1.5 above the fins) | always fitted, on a **fan holder** (underside 1.5 above the fins, fan 7.5 above them), blowing down |
| Fan holder feet | in front of and behind the window | left and right of the window (in front is the fan lead, behind is the port cover) |
| Fins stand above the lid | 9.1 | 4.8 |
| Height over everything | 38.3 without the fan, 55.8 with it | 51.5 with the fan (34.0 without it) |

Everything else is the same: base, body size (211.8 x 163.8 x 29.2), openings, port and port cover, extension section, labels.
The body cannot get lower. Its height is set by the HSD cable plugs (lid underside 17.2 above the board), not by the heatsink.
Clearances are unchanged. The script draws parts at nominal size; shrink is set in the slicer, so nothing in the geometry assumed nylon shrink.

### How the cooling works

- The heatsink is stuck on the chip with thermal adhesive tape. Its fins run **front to rear**, so the channels point at the rear exhaust slots.
- The fan sits on the printed holder over the fins and **blows down**. The holder is 1.5 mm above the fin tips; its 6 mm thick plate with a 38 mm hole is a short duct between fan and fins. It takes cool air from above the lid, not warm air from inside the case.
- The fan's weight is on the lid, not on the chip. The tape only holds the heatsink (most of these heatsinks have no screw holes).
- The air leaves the channel ends. The upper part leaves above the lid. The rest goes into the case and out of every slot: 26 slots, 1320 mm2 (660 front and 660 rear and sides; the old target was 600 each way). The 3 mm gap round the heatsink adds 516 mm2.
- The fan lead leaves the fan at its front-right corner, drops past a notch in the holder and down the window gap at the heatsink's front-right corner (the corner nearest J1101), then runs low over the module to J1101. About 64 mm with some slack. Buy a fan with a lead of 80 mm or more.

### Measure first: where the chip is

**The heatsink position is not known from a drawing.** `SINK40_CENTRE` in `supernova_board.py` is the RK3568 centre read off a Geniatech photo (x 57.7, y 31.5 in the board frame: 51.7 mm from the module's left edge and 19.6 mm from its antenna edge, +/- 1 mm). The chip height (top 4.1 above the Nova Core, +/- 0.3) and size (19 x 19, turned 45 degrees) are also estimates. They are the same numbers the aluminium case uses.

- The window is 3.0 mm bigger than the heatsink all round. The fit check moves the heatsink 2 mm in x, in y and both at once, and the chip 0.3 up and down. It still keeps 1.0 mm to the lid and 1.2 mm to the fan holder.
- Measure the chip centre on the real module before printing the lid. If it is more than 2 mm off, change `SINK40_CENTRE` and run `python3 supernova_plastic.py --pla` again. Window, holder feet, holder and fan all follow it.
- With the module on the board, measure from the Nova Core's left edge and top edge (the edge with the gold fingers), or measure on the module and add 6.0 (x) and 11.87 (y).

### Parts to buy (PLA test print)

| Qty | Part | Notes |
|---|---|---|
| 1 | Heatsink 40 x 40 x 20, black, finned | Jienk 4-pack, Amazon B09M65L7Y3. Sizes as the owner gave them; fin count and base thickness not checked (the model assumes a 3 to 4 mm base) |
| 1 | Thermal adhesive tape, about 0.25 thick, cut to 40 x 40 | heatsink to chip |
| 1 | Fan 40 x 40 x 10, **12 V**, 2-wire lead with a JST PHR-2 plug, lead 80 mm or longer | plugs into J1101 (12 V, PTC 0.2 A). Red to pin 1. 0.1 A or less |
| 18 | M3 heat-set insert, 5.7 long, 4.6 outside | 4 board standoffs, 6 lid bosses, 4 in the lid for the holder, 4 in the holder for the fan |
| 4 | M3 x 6 pan head | board |
| 6 | M3 x 10 countersunk | lid |
| 4 | M3 x 18 countersunk | holder to lid (5.7 of thread in the insert) |
| 4 | M3 x 14 | fan to holder |
| 4 | M2.5 x 4 pan head | module to the Nova Core (no plate) |
| 3 + 3 + 3 | M2.5 x 10 standoffs, M2.5 x 4 wafer head, M2.5 x 8 pan head | video card, as in production |

Not needed: the plate, its spacers, the M2.5 x 10 plate screws, the thermal pad, the 62 x 40 heatsink.

### Printing in PLA on the Creator 5 Pro

| Setting | Value |
|---|---|
| Profile | Flashforge's own PLA profile in Orca-Flashforge, then the changes below |
| Nozzle | 205 to 220 C, as the spool says. The normal 0.4 nozzle is fine |
| Bed | 55 to 60 C, PEI plate, no glue |
| Chamber | heater off; leave the door or top cover open so PLA does not clog from heat creep |
| Part fan | 100 % after the first 3 layers |
| Layers and walls | 0.2 layers, 5 walls (walls come out solid), 5 top and 5 bottom layers, 25 % gyroid infill (only the bosses and standoffs have any inside) |
| Shrink | 100 %. PLA shrinks only about 0.2 to 0.3 %. If a 100 mm test bar comes out short, set 99.8 % |
| Orientation | as the STL files are: base open side up, lid top face down, fan holder top face down (legs up), port cover top edge down |
| Supports | none |
| Brim | only the port cover (it stands on a 45 x 5 edge): 5 mm brim. Base, lid and holder need none |
| Second colour | as in production: `lid-inlay` on a second toolhead, or leave it out for engraved text |
| Inserts | hole 4.0 (`INSERT_D`, "PLA"). Iron at about 210 to 230 C, press slowly, let it cool |

The 4.0 hole is what the usual makers of this insert (CNC Kitchen, Ruthex, M3 x 5.7) recommend for PLA, from memory, not re-checked. Print a small coupon with 3.9, 4.0 and 4.1 holes first and use the one that grips without cracking.
The 3MF `supernova-pla-all.3mf` has the same four plates as production: base + port cover + fan holder; lid + inlay; dummy boards + TPU parts; extension section. The TPU parts are the production files (they do not depend on the case material). The dummy Nova Core `supernova-pla-test-fit-core.stl` has the 40 x 40 heatsink outline instead of the plate.

### Assembly (PLA test print)

1. **Inserts.** 4 in the standoffs, 6 in the base's outside bosses, 4 in the lid top beside the window, 4 in the fan holder.
2. **Module.** Push it into its connector and swing it down. Plug the two Wi-Fi leads on. Fix it with four M2.5 x 4 pan heads.
3. **Heatsink.** Clean the chip top and the heatsink base with isopropyl alcohol. Lay a straight edge across the chip first: nothing within the 40 x 40 footprint may stand higher than the chip (see "Still unknown"). Stick the tape on the heatsink, then put the heatsink on the chip with the **fins running front to rear** (from the connector edge toward the gold fingers) and its centre on the chip centre. Press for 30 s.
4. **Modem, SIMs, board, card, antennas**: production steps 3 to 7.
5. **Fan lead first.** J1101 cannot be reached once the lid is on. Plug the loose fan into J1101 now (check red goes to pin 1). Lay the lead low over the module to the heatsink's front-right corner.
6. **Lid.** Lower the lid and pass the fan up through the 46 x 46 window (the fan is 40 x 40), so the lead runs up the window gap at the heatsink's front-right corner. Fit the lid screws as in production step 8.
7. **Holder and fan.** Lift the fan, slide the holder under it so the lead sits in the holder's front-right notch, and fix the holder with four M3 x 18 countersunk screws. They sit outside the fan, so later the holder can come off with the fan still on it.
8. Put the fan on the holder, label down (blowing toward the fins), lead at the front-right corner, and fix it with four M3 x 14. Tie any spare lead so it cannot reach the fan blades.

To open it: take the fan off the holder (4 screws) and the holder off the lid (4 screws), take the lid off and let the fan pass down through the window, then unplug the fan from J1101.

### Still unknown (PLA test print)

- Where the chip is (see "Measure first"), how high it is, and whether its top is flat and bare.
- **Whether anything under the 40 x 40 footprint is taller than the chip.** The SMARC standard allows parts up to 3.0 on the module; the model assumes 1.2 or less under the heatsink (0.45 mm below its base). A taller inductor or capacitor would hold the heatsink off the chip. Fix: a 20 x 20 copper shim of the right thickness under the heatsink, or a smaller heatsink.
- The heatsink itself: base thickness, fin count, whether the 20 mm includes the base, flatness.
- How well 0.25 tape on a chip this size holds a 40 mm heatsink in a moving car. Fine on the bench; watch it on the first drive.
- Temperatures. Nothing is measured. Log the chip temperature (`/sys/class/thermal`) and the case surface on the first runs.
- The 4.0 insert hole in this PLA, and PLA bridges and overhangs on this printer.
- Fan lead length and which corner of the fan it leaves from on the fan you buy.

## What is measured and what is estimated

Measured from the KiCad board files (positions good to 0.05 mm): both board outlines, all holes, every part position, where the video card sits on the Nova Core.

From datasheets: heights of the connectors, the big inductor, relays, SIM holders; the HSD connector housing (12 wide, from 1.40 to 15.55 above the Nova Core); the 3.0 mm gap between the two boards; USB-C plug limits; the SMARC plate size.

**Estimated, not measured:**
- The cable-side HSD plug: 12.4 wide, top at 16.2, about 20 mm long. Only the two-way plug's datasheet was found. The lid height (17.2 above the board) is set by this number.
- The 12 V plug length and how the wires leave. Height of the 12 V header without a plug.
- USB-C socket height (3.3) and the height of its centre (1.6).
- Pin length under the board: 2.5 mm assumed at the 12 V header, 1.5 at the USB-C shell. The standoffs give 6.0.
- The big capacitor's maximum height (10.5).
- Module: thickness and part heights are the SMARC standard's limits, not Geniatech's numbers. The chip height (about 1.4) is from memory. The two Wi-Fi sockets were read off a photo (+/- 1 mm).
- Modem: thickness, screw head height, position and type of its antenna plugs.
- Heatsink size and how well it cools. The heat figures are estimates: about 8 W typical, 14 W at most for the whole box.
- SMA connector size inside the case.
- Printer limits: 10 mm bridges and 45 degree overhangs in PC, insert hole sizes, PC print settings.
- Expected chip temperature with this cooling (from the research note, not tested): about 62 C in 40 C free air, about 71 C in still air behind trim, and too hot at full load in still air without the fan.

## Fit check

The script checks, and fails loudly on, all of these:

1. Every board part, plug and cable room against base, lid and port cover (252 pairs). Parts must be 1.0 mm from the lid and 0.3 mm from the base; plugs 0.3; cables 0.2.
2. Named features: card bosses, DIP guide walls, window rim, lid lip, board standoffs, fan-bridge bosses, LED tubes. The heatsink must be 1.5 mm from the lid all round.
3. The lid against the tallest things under it.
4. Base against lid. Each printed part is one piece. The exported lid, turned back over, equals the designed lid (so it cannot come out mirrored).
5. An SMA connector in each of the six holes against the parts near it.
6. Vent area, fan bridge against heatsink, the 32 x 32 fan pattern.
7. Labels: no overlap with each other, with holes or with the lid edge; stroke width.
8. Bridges under 10 mm.
9. Expansion port and extension section: the cover against base, lid and gold fingers; the board's set-down move (down flat 1.5 mm toward the rear, then forward) with everything that is on the board, once without the video card and once with it; the cover has no overhang as printed; an add-on board of the largest proposed size with its socket, tongue and part heights against case, section and cover (40 pairs); the section against the case, its lid, and a second section; the four joint screws and the room for the hex key; the section's vent area.
10. Every printed part inside 256 x 256 x 256 in its print orientation, with a 3 mm margin.

Last result: `FIT: PASS` (2026-11-30, with the expansion tongue on the board). With an add-on board: add-on front edge to the case's rear wall 0.78, socket to the bottom of the port 0.85, add-on parts to the section's lid rib 1.20. Without one, smallest clearances: USB-C plug to its opening 0.34 (at a corner, against the largest plug the standard allows), HSD cable plug to its slot 0.40, car harness plug 0.46, 12 V header 0.48, HSD housing to slot 0.55 (below it), set-down move 0.4 to spare with the card on, lid to HSD cable plug 1.00.

PLA test print (`--pla`, 2026-12-01): `FIT: PASS`, 352 pairs plus the 40 add-on pairs, 0 failed. It also checks the heatsink 2 mm off in x and y and 0.3 up or down (lid 1.00, holder 1.20 at worst), the fan holder screws, and the fan lead (0.29 to the lid at the rounded window corner, 0.50 to the holder). The production run and `supernova_aluminium.py` were run again after the change: both `FIT: PASS`, and their STL, 3MF and PNG files came out byte for byte the same.

## Second video card (2026-12-02)

The Nova Core grew from 126 to 204 mm wide for a second card position, J13 (see `hw/README.md`, Second video card).
Card 2 is the same card as card 1, moved 78 mm right and 70 mm toward the rear, same way round.

- Both cases are 78 mm wider. Two more board standoffs at MH5/MH6, tied to the right wall.
- Card 1's HSD plugs used to stand in the right wall; the board now goes on under them, so they and their mated cable
  plugs are inside the case and the cables leave through two slots in the right wall. The Nova Core parts under them
  are 1.2 mm high or less (the model has a 1.2 mm low zone there; 0.15 to 0.2 mm to the plugs).
- Card 2's HSD housings pass through the right wall at y 10 and 42; its tap lead leaves through the rear wall at
  x 118.75. The third rear SMA hole moved to the left wall (y 62).
- Lid: card bosses for all six card holes, two DIP windows with chimneys and legends, a sight tube for card 2's LED,
  labels ICC 2, DISPLAY 2, TAP 2, DIP SWITCH 2.
- Aluminium case: the same changes; its floor ribs, troughs and fins run over the new part. There is no post at
  MH5 (it would be 1.0 mm from card 2's edge, under the 1.5 mm the script asks for); the board is held there by MH6
  and the right-wall web. Its thermal budget counts 2.5 to 2.75 W more for card 2.
- Run on 2026-12-02: plastic, `--pla` and aluminium all `FIT: PASS`.

### Car USB-C, CarPlay USB-A and UWB (2026-12-02, round 2)

The Nova Core got three new parts near the front edge, and the board model has them (`supernova_board.py`, `CORE_PARTS`):
J1301 USB-C (device port to the car's USB, x 128.5 to 137.5, same HRO part as J5, in a second edge notch at x 126.25 to 139.75),
J1302 USB-A for CarPlay (x 141.2 to 155.8, 7.0 high, estimate), U1305 the Qorvo DWM3001C UWB module (x 166.9 to 186.1,
y 128.4 to 155.6, 3.4 high, estimate; antenna end at the front, board keep-out y 146 to 156.5) and U1307 (SOIC-8). Their
shell legs under the board are in `UNDER_PARTS` (1.5 deep, assumed). Mated plugs: the largest USB-C plug in J1301 and a
17 x 8 USB-A overmold (estimate) in J1302.

- **Plastic case** (both variants): two more front openings (table above), labels CAR USB (second row) and CARPLAY.
  MH2's standoff tie to the front wall is shortened on its right so it stays 1.05 from the car USB-C plug. Plastic lets
  the UWB signal through; nothing else is needed for U1305.
- **Aluminium case**: the same two front notches (1.1 clearance, like SERVICE), labels CAR USB and CARPLAY (second row,
  clear of the logo panel). MH2's post web now runs to the front wall instead of the right wall (the old web would
  have crossed J1301, J1302 and U1305). The floor rib at x 133 moved to x 124 (it came 1.6 from J1301's legs; 2.0 needed).
  **UWB window**: metal blocks UWB, so the lid top has a 23 x 13 window over the module's antenna end (x 165 to 188,
  y 142 to 155). It is closed by a printed plastic plug, `supernova-aluminium-uwb-window.stl` (print in PC or ASA, not
  metal): a 0.8 plate that sits in a pocket from the inside (1.5 ledge all round) and a boss that fills the window flush
  with the lid top, 0.15 play each side. Glue it in from the inside. The window only opens upward; the front and side
  walls are still metal, so UWB range to a phone low in the footwell may be short. Test it in the car.
- Run on 2026-12-02 (round 2): plastic 354 pairs, `--pla` 488 pairs, aluminium 480 pairs, all `FIT: PASS`.
  Smallest new clearances: plastic, car USB-C plug 0.34 and USB-A plug 0.49 to their openings; aluminium, both plugs
  1.10 (1.0 needed), UWB module 2.05 to the metal, module top to the plastic plug 14.3.

## Known board problems (not caused by the case)

The script prints these every run. They need a board fix or a decision.

- **The GNSS antenna plug on the Nova Core (J9) sits under the DISPLAY HSD housing.** The bare socket clears; a mated plug does not (about 0.3 to 1.1 mm too tall). The LTE-M socket (J8) just clears the ICC housing with no margin. Fit and check on real boards before relying on either.
- **The board-to-board connector on the video card is drawn rotated**, so most pins meet the wrong signal. This is an electrical fault, to fix before ordering. The case assumes the card stays where it is drawn.
- The video card has plain holes and nothing to screw into. Soldered nuts on the card (like the ones the Nova Core has for the module) in the next card revision would remove the wafer-head screws and the standoffs' loose fit.
- The modem SIM belongs to the customer, but its holder faces inward and the customer is told not to open the box. This case has no SIM hatch. Decide: fit the SIM before shipping, or allow the lid to be opened for it.

## Aluminium case and the expansion port

`supernova_aluminium.py` still ends with `FIT: PASS` with the new board. It has **no expansion port**. Its rear wall is closed and the gold-finger tongue stays inside: 3.1 mm from the metal, 3.0 mm from the nearest SMA connector (the script checks 1.5).
I left the port out on purpose. Three of its six SMA holes sit right above the tongue, and a mated socket would touch their nuts (0.00 mm in the model). A port would mean moving the SMA holes and making a metal extension. For add-on boards use the printed case.

## Not checked yet

- The expansion port, the cover and the extension section are drawn and checked by the script only. Nothing is printed.
- The socket: 39.0 x 7.3 x 11.05 is from the Samtec catalog page. I could not open the full drawing. Not confirmed: how deep the tongue goes in (8.4 assumed), where the add-on's front edge ends up (4.15 behind the Nova Core's edge assumed), the size of the solder tails. If the socket is longer, the 6.0 mm start of the add-on's full width must grow (`ADDON_BODY_Y`).
- How well the cover holds with 0.15 to 0.2 mm of play, and whether it rattles. Glue a strip of felt on it if it does.
- Whether two M3 screws per side keep a long chain of sections stiff. Screw every section to the car through its ears.
- Inserts pressed in sideways into the corner blocks. Print a test block first.
- Heat from an add-on board. The bay has vents but no heatsink window and no fan.
- Nothing has been printed. No fit on real boards, no fit behind the Ocean's console trim (the free space there is unknown).
- The real HSD cable plugs of the car and of the ICC lead: shape, size, straight or angled, how far they need to go in. Measure them. If they are taller than 16.2 mm above the board, raise `LID_CLEAR` or the plug height in `supernova_board.py`.
- Head height of the wafer screws under the card. There is 1.7 to 1.8 mm between the card and the parts below two of the holes. The model shows 0.4 mm left with a 1.0 mm head against the 1.6 mm part blanket.
- Whether the lid bosses really meet the standoffs (it depends on print accuracy over 27 mm of height). Check with the dummy boards.
- Whether the three lid posts are stiff enough for the 30 N plug-in force and for a pull on a latched cable (the latch holds up to 110 N). The HSD cables have no strain relief on the case.
- Cooling in a real car. The fan header (J1101) is on the board since 2026-12-01; whether a 12 V fan survives the car's load-dump and jump-start voltages depends on the fan.
- Warping of a 212 mm long PC part on this printer, and the shrink value.
- Insert hole size for the inserts you actually buy.
- How well 0.4 mm inlaid text prints, and how exact the printer lines up two toolheads. The DIP legend uses 3.5 mm capitals (0.9 mm stroke); the usual advice is 4 mm or more.
- The USB-A plug size (no standard limit) and the J1302 receptacle height (7.0, from memory). Measure the CarPlay cable you will use.
- UWB through the aluminium lid window: range and angle with the window only facing up. In the plastic case: range near the boards.
- Antenna tuning. Stick-on antennas shift a little on plastic and near the boards. The nRF9151 approval also limits which antenna may be used.
- Which way the DIP sliders are ON.
- Vibration, rattle, and a hot-car soak test.
- The TPU grommets and the dust plug are first guesses (0.1 mm squeeze per side).
- That every toolhead can reach the full 256 x 256 plate. The base with ears is 236 x 169.

### Quick test prints (PLA, before the full case)

Print these first. They use about 40 g and a couple of hours instead of a whole base.

| File | What it checks |
|---|---|
| `supernova-pla-test-slice-front.stl` | The connector end of `supernova-pla-base.stl`: the first 37 mm, cut straight off. Same orientation as the base (open side up, no supports). Checks the plug openings, the wall, the 45 degree opening tops, the two front board standoffs and their insert holes. Plug the real HSD, power and CAN plugs through the openings. About 29 cm3 |
| `supernova-pla-insert-coupon.stl` | A 42 x 14 x 8 block with three M3 insert holes: 3.9, 4.0 and 4.1 (one, two and three dots on the side). Use the size that grips without cracking, then set `INSERT_D` for PLA |

The slice is cut from the exported STL, so it always matches the base. To recut it after changing the case, cut the base below y = 30 in the slicer (or with any mesh tool).

`supernova-pla-test-plate.3mf` has both parts on one 256 x 256 plate for the Creator 5 Pro (slice 236 x 37, coupon beside it, 10 mm from the edges).

**Silk PLA** (the owner's first test is in blue silk PLA). Silk PLA looks good but its layers bond less well than plain PLA, so it is fine for checking fit and not for judging strength:

| Setting | Silk PLA |
|---|---|
| Profile | Flashforge PLA profile, then the PLA table above, with these changes |
| Nozzle | 215 to 230 C, as the spool says (silk usually wants the top of the range) |
| Speed | outer wall 60 mm/s or slower: it keeps the shine and the 45 degree opening tops clean |
| Part fan | 80 to 100 % after the first 3 layers |
| Inserts | silk cracks more easily than plain PLA. Heat the insert, press slowly, do not twist. If 4.0 cracks, try 4.1 before deciding: the final case is plain PLA or PA6-GF, so a silk result only tells you the direction |
