# Nova Light enclosure (3D printed, Flashforge Creator 5 Pro)

Two parts, base and snap-on lid, for the 86 × 48 mm Nova Light board (Ocean Live device v0.2). It is built for the spider-port (DLC1) install: one cable exit carries both harness leads (OBD plug for power, DLC1 plug for the CAN buses), and the ears let you zip-tie the box to the spider-port harness under the dash. The same box works for the OBD-only harness.

Made by `enclosure.py` from the board file's real part positions. Each run ends with a fit check against a model of the board. Last run: **FIT: PASS**.

![Lid from above](preview-lid-top.png)
![Base with the board in it](preview-base-with-board.png)

## Files

| File | What |
|---|---|
| `ocean-live-enclosure-all.3mf` | **One box, one plate:** base, lid (with its labels), test-fit board, test SIM, TPU grommet and feet. Open in Orca-Flashforge (or OrcaSlicer) |
| `ocean-live-enclosure-batch.3mf` | **Three complete boxes** on one plate, for making several |
| `ocean-live-enclosure-tpu.3mf` | Only the TPU parts, for their own cool print (see Printing) |
| `ocean-live-enclosure-base.stl`, `-lid.stl`, `-lid-labels.stl` | The same parts as STL. The lid is already turned top-down. Lid and labels share one origin |
| `ocean-live-enclosure-tpu-grommet.stl`, `-tpu-foot.stl` | The TPU parts as STL (print 4 feet) |
| `test-fit-board.stl`, `test-sim.stl` | A printed copy of the board and a nano-SIM, for checking the box before a real board goes in |
| `preview-*.png` | Pictures |
| `enclosure.py` | The source. Change a number at the top and run it again |
| `enclosure_dev.py`, `dev-*` | The dev box with the debug-probe bay (below) |
| `spider_cap.py`, `spider-port-cap.stl` | The cap for the car's spider port (below) |

The 3MF files are plain 3MF: only the standard model file is inside, nothing made for one brand of slicer. No Bambu files, no saved print settings.

## Size

- **119.5 × 53.7 × 18.0 mm** outside, 143.5 mm long with the ears. The TPU feet add 1.0 mm underneath.
- Walls 2.22 mm, floor 2.4 mm, lid 2.0 mm.
- 7 mm clearance over the board. The board sits on 4 standoffs, 5 mm above the floor.
- 30.4 cm³ base + 14.7 cm³ lid, about 48 g in ASA.

## Openings and labels

The lid says what each end is for: **CAR / HARNESS**, **ANTENNA**, **SIM** with an arrow to the slot, and the name plate in the middle.

- **Harness end (J5):** a 14 mm wide slot, open to the top of the wall. A finished harness, plug already on, drops in from above and the lid closes the slot. (The old closed hole was 12 mm wide and the plug is 17 mm, so the wires had to be threaded through before the plug went on.) Inside, the cables lie on a block that has a tunnel underneath. Run a zip tie (up to 3.6 mm wide) through the tunnel and around the cables, so a pull on the cable never reaches the GH plug. The TPU grommet fills the slot around the cables.
- **Antenna end (J1):** a hole for an SMA bulkhead (the threaded antenna socket on a short u.FL lead). Two ribs inside hold the socket's 8 mm hex so it cannot spin when you screw the antenna on. Or leave the hole empty and stick a flex LTE antenna to the flat inside of the lid. ASA and PLA let radio through. **Never print this box in a carbon-fibre filament** (names ending in -CF): carbon blocks the antenna. The antenna still needs to be a type within the nRF9151 grant (not chosen yet).
- **SIM:** a 14 × 2.8 mm slot in the long wall in front of J3. Push the card in through the slot with a fingernail or a pin. Push again and it pops out about 1.2 mm past the outside of the wall.
- **Tag-Connect (J4):** take the lid off to program the board.

## How it closes: snaps, no screws (current setting)

`HARDWARE = False` in `enclosure.py`. You need no screws or inserts, only zip ties for the cables.

- **Board:** drops onto 2.9 mm pegs that go through its 4 mounting holes. Four pillars under the lid stop 0.2 mm above the board. They keep it on the pegs. They do not squeeze it.
- **Lid:** snaps on. Four ridges on the lid's lip click into grooves in the two long walls. To open, lift at the thumbnail notch in the middle of the back wall.

Why snaps and not screws: the printer study says a snap lid is fine in plain ASA, and screws only become necessary in glass-filled plastic or on a much bigger box. The old snap had three weak points, and all three are changed:

| Old snap | Now |
|---|---|
| Caught only 0.20 mm per side, about the same as the printer's error | Catches **0.35 mm** per side |
| Round ridge in a round groove, a shallow hold | A 30° ramp to push in, a 45° flank to hold |
| One groove sat right above the SIM slot and thinned that wall | Grooves on the SIM side moved 10 mm away from the slot. The script fails if a groove comes within 3 mm of an opening |

Once clicked in, each ridge sits loose in its groove with 0.15 mm of room. Nothing is under load while the box sits in a hot car, so heat cannot slowly bend the snap open. The walls flex about 0.35 mm when you press the lid on, which is under 1 % stretch (estimate). ASA takes about 3 %.

If the snaps feel too loose or too tight on your prints, change `SNAP_IN` by 0.05 to 0.1 and run the script again. If you want screws anyway, set `HARDWARE = True` (see Hardware).

## The four toolheads

Each extra is a switch at the top of `enclosure.py`. Set it to `False` and run the script again to drop it.

| Switch | Toolhead | What you get |
|---|---|---|
| (always) | 1 | Base and lid body, black ASA |
| `LABELS = True` | 2 | The lid text in a second colour of **the same plastic** (white or light grey ASA on a black ASA box). The text is real geometry, 0.4 mm deep, in the face that lies on the plate. Only the first 2 layers change colour, so the print stops for a colour change only a few times |
| `TPU_PARTS = True` | 3 | A TPU cable grommet and 4 push-in feet. The feet stop the box buzzing against trim |
| `BATCH_PLATE = True` | | The three-box plate file |

With `LABELS = False` the same text is engraved 0.4 mm deep in one colour. The grooves are at most 1.3 mm wide, so they print cleanly face down without supports.

Letter sizes follow the printer's limits: letters 4.2 mm tall or more, lines 0.85 mm wide or more. The letters are drawn by the script itself, so no font file is needed.

**In the slicer:** in the 3MF the lid is one object with two parts inside it, "lid body" and "lid labels". Click the lid in the object list, open it, and give "lid labels" filament 2. If your slicer shows the lid as a single part instead, delete it, then load `-lid.stl` and `-lid-labels.stl` together and answer **Yes** to "load as one object with multiple parts". They line up by themselves.

## Printing on the Creator 5 Pro

No supports. Base: open side up. Lid: top face down (already turned in the files). 0.4 mm nozzle, 0.20 mm layers.

Set **5 wall loops** in the slicer. The walls are 2.22 mm, which is exactly 5 printed lines (0.42 + 4 × 0.45 mm), so they come out solid. The lid lip is 1.32 mm, exactly 3 lines. Use 5 top and 5 bottom layers and 25 % infill. Leave "elephant foot compensation" at 0.1 and "X-Y hole compensation" at 0: the holes are already drawn bigger in the files (0.2 mm for upright holes, 0.3 mm for holes through a wall), and the edges that touch the plate have a 0.4 mm chamfer.

### 1. PLA test fit (do this first)

- Profile: Flashforge PLA. Nozzle 210 °C, plate 55 °C, **chamber heater off, door and top cover open**.
- Print `ocean-live-enclosure-all.3mf`. Toolhead 1: any PLA. Toolhead 2: a second PLA colour for the labels. The test board and test SIM can use either.
- The TPU parts are in the same file. Printing TPU in the same job as PLA is something Flashforge calls experimental. It is simpler to delete the five TPU objects from this plate and print `ocean-live-enclosure-tpu.3mf` on its own.
- Leave the prime tower on. Flashforge says idle nozzles ooze without it.
- PLA softens in a hot car (around 55-60 °C). Use it for test fits only, never in the car.

### 2. ASA (the real box)

Black ASA. It lets radio through, it does not soak up water, and it stays stiff to about 96-100 °C, above the 70-85 °C a parked car reaches behind the dash. PETG is not good enough for the car: it softens at about 69 °C.

| Setting | Value | Where it comes from |
|---|---|---|
| Profile | "Flashforge ASA Basic @FF C5P" | ships with the slicer |
| Nozzle | 265 °C first layer, then 270 °C | that profile |
| Plate | 110 °C, textured PEI (the plate in the box) | that profile |
| Chamber | 60 °C. Door and top cover **closed**. Let it heat for 30-50 minutes first | that profile; Flashforge's heat-up times |
| Fan | off for 3 layers, then 40 % at most | that profile |
| Drying | 80 °C for 4-8 hours in a filament dryer, if the spool has been open a while | estimate |
| Sticking | glue stick on the plate and a 5 mm brim on the base (it is over 100 mm long) | estimate |
| Shrink | set the filament's "Shrinkage (XY)" to 99.5 % to start | estimate. Print a 100 mm bar, measure it, correct the number |

- **Toolhead 1:** black ASA, everything. **Toolhead 2:** white or light grey ASA for "lid labels". Keep the prime tower on.
- **Delete the five TPU objects from the plate** before slicing. Flashforge forbids TPU (and PLA and PETG) when the chamber is above 45 °C.
- The printer has no filament dryer or dry box. Feed each spool from its open holder.
- ASA shrinks more than PLA. Without the shrink setting a 120 mm box comes out 0.5-0.8 mm short. A PLA test proves the shape, not the final fit, so check the first ASA box with the real board too.

### 3. TPU parts (separate, cool print)

- `ocean-live-enclosure-tpu.3mf`: one grommet and four feet. TPU 95A on any toolhead (toolhead 3 if you keep it loaded there).
- Nozzle 230 °C, plate 35 °C, **chamber heater off, top cover off**, fan 70 %. Print slowly (the printer's silent mode, about 3-4 mm³/s). Dry the TPU first: 70 °C for 8 hours. A thin coat of glue stick on the plate helps it come off again.
- One reviewer could not push 95A TPU through the feed tube and fed it from above instead.
- **Grommet:** it prints top face down. Slide it down into the cable slot before the lid goes on. The slot is wider on the inside than on the outside, so the grommet cannot be pulled out through the wall. A slit lets you open it around the cables.
- **Feet:** push each stem through one of the four small holes in the floor, from below, until the mushroom head pops through inside. Do this before the board goes in.

### 4. Three boxes at once

`ocean-live-enclosure-batch.3mf` holds 3 bases and 3 lids. A 42 mm strip is left free at the right edge for the prime tower (it needs 38 mm). Four boxes do not fit: the ears make each base 143.5 mm long. Parts come within 3 mm of the plate edge. It is not confirmed that all four toolheads reach that far; check the slicer's warning before you print.

## Test fit before the real board arrives

The test-fit parts (in the same 3MF) are a printed copy of the board: its real outline and 4 holes, with blocks at the tallest parts (harness connector J5, SIM holder J3, inductor, TVS, nRF9151, u.FL, the SOIC rows). The other is a nano-SIM (12.3 × 8.8 × 0.67 mm).
- Print the board flat, with no supports. At 0.2 mm layers the SIM prints about 0.6 mm thick, which is fine for checking the slot.
- The SIM-holder block has a card pocket at the real card height, open at the board edge. With the board in the base, the test SIM should slide through the wall slot into the pocket and pull back out. There's no spring, so it doesn't pop out like the real holder does.
- Check: the board drops onto the pegs, the lid snaps on with a click and lifts off at the notch, nothing touches the lid, the grommet slides into its slot, and the feet push in.

## Hardware (optional, `HARDWARE = True`)

Screws instead of snaps. The script was run this way too and the fit check passes.

| Part | Qty | Note |
|---|---|---|
| M3 heat-set inserts, 5.7 mm long, 4.6 mm outside (e.g. Ruthex M3 standard) | 8 | 4 in the board standoffs, 4 in the corner bosses. Hole 4.0 mm for ASA and PLA |
| M3 × 6 screws | 4 | board to standoffs |
| M3 × 8 screws (button or pan head) | 4 | lid; the heads sit on top of the lid |
| SMA bulkhead pigtail to u.FL, ~10 cm | 1 | optional, if you use an external antenna |
| Zip ties, 2.5-3.6 mm | 3+ | cable anchor + ears |

- The insert holes in the standoffs now stop 1.2 mm above the outside of the floor. Before, they ran to 0.9 mm.
- Print one base and test the inserts before printing more. If they go in too loose or too tight, change `INSERT_D` in `enclosure.py` (4.0 → 3.9 or 4.1) and run it again. The 4.0 mm figure is from memory of the maker's chart, not from a measured insert.
- Set inserts with a soldering iron at about 240-260 °C for ASA (about 200-220 °C for PLA).

## What the fit check covers

Every run prints one line per part and stops with an error if anything is wrong.

- The check runs on the **STL files it has just written**, read back in, with the lid turned over again. So it tests what you will print, not only the drawing. (The old script wrote a mirror image of the lid and never noticed. The dev box's probe pads ended up on the wrong side.)
- Parts in the model: the board, its tallest parts, the mated JST GH plug and the harness wires, the SMA socket and its lead, the SIM card fully ejected, the TPU grommet and feet. With `HARDWARE = True`, the screws too.
- It fails on any overlap, and on any gap under 0.15 mm unless the two parts are meant to touch (the board on its standoffs, the lid on the walls).
- It fails if a part that belongs inside the box sticks out of the hollow.
- It fails if a part is off the plate, too tall for the printer, or on top of another part.

## Changing it

The numbers at the top of `enclosure.py` set everything: wall thickness, gaps, opening sizes, snap size, label sizes and ear size. Run `python3 enclosure.py` to rebuild the files, the pictures and the fit check (needs Python with `manifold3d`, `numpy` and `matplotlib`).

## Not checked yet

Nothing here has been printed yet. Everything below is still open.

- **Opening the 3MF in Orca-Flashforge.** The files were checked by reading them back: every mesh is closed and only standard 3MF is inside. They were not opened in the slicer. It is not confirmed that the lid shows up as one object with two parts; the STL way above is the fallback.
- **The snap.** The catch depth, the ramp angles and the "under 1 % stretch" figure are calculated, not felt. Expect to tune `SNAP_IN` once.
- **The TPU parts.** The grommet's fit in the slot, the size of its cable opening (10 × 6.2 mm) and how hard the feet are to push in are all estimates. 95A TPU is stiff. If the feet will not go through, make `FOOT_HEAD` smaller.
- **The cable bundle.** Modelled as 9.6 × 5.8 mm (a Cat5e lead plus a power pair). The real harness is not built yet.
- **The SMA socket.** The 8 mm hex and the 8.5 mm long body behind it are typical sizes, not a measured part. If your socket has no hex inside, set `SMA_RAILS = False`.
- **Antenna inside the lid.** The lid is 7 mm above the board. Stick-on antennas like 10 mm or more from a board, and plastic behind them shifts their tuning a little. Not measured.
- **Colour line-up between toolheads.** Flashforge gives no figure. The letters are wide enough that 0.15 mm of error will not show.
- **Reach of each toolhead** near the plate edge (matters for the three-box plate).
- **Shrink in ASA**, and how the box holds up at 85 °C. ASA's margin under load is thin (it starts to give at 86-92 °C under heavy load), which is why nothing in this box is left under load.
- **Print temperatures** come from the slicer's Flashforge profiles. Drying times, glue and brim are estimates.
- Real part heights come from the parts' datasheet heights, not a measured board. Check on the first PLA print.
- The GH plug length (9 mm, wires included) is an estimate. The harness end has room to spare.
- The DLC1 mating plug isn't identified yet. The box only fixes where the cable leaves, not the harness itself.

## Dev / research box (`enclosure_dev.py`)

For boards with JLC's **edge rails snapped off** and the **RP2040-Zero debug probe inside**, so the probe wires never move and never lift the J4 pads. Same snap lid, harness slot, SIM slot, antenna hole, labels and TPU parts as the box above. `enclosure_dev.py` holds only the numbers that differ; all the geometry is in `enclosure.py`, so a fix there reaches both boxes. Run `python3 enclosure_dev.py`. Last run: **FIT: PASS**.

![Probe bay](dev-preview-probe-bay.png)

| File | What |
|---|---|
| `dev-enclosure-all.3mf` | Base, lid with labels, test-fit board, test SIM and TPU parts on one plate |
| `dev-enclosure-tpu.3mf` | Only the TPU parts |
| `dev-enclosure-base.stl`, `-lid.stl`, `-lid-labels.stl`, `-tpu-*.stl` | The same as STL |
| `dev-preview-*.png` | Pictures |

- **Size:** 140.3 × 53.7 × 18.0 mm (164.3 mm with the ears). 36.2 cm³ base + 17.4 cm³ lid.
- **Rails: snapped off** (`RAIL = 0`). JLC's order adds 11 mm rails on each long side (86 × 70 mm for the 86 × 48 board). Snap them off along the score line, bending each rail away from the parts, and file the edge smooth. To keep them on instead, set `RAIL = 11.0` and run it again (tried: the fit check passes, the box becomes 75.7 mm wide).
- **Probe bay** (antenna end, SIM side): the RP2040-Zero lies in a pocket, USB-C facing the long wall; the cable plugs in from outside. Two pads under the lid hold its far end down. The lid marks the opening **USB**. Set `PICO_L, PICO_W` for another probe board (a full Raspberry Pi Pico is 51 × 21 mm and needs a longer box).
- **USB-C opening:** the fit check now tests the cable **plugged in**, with its moulded grip reaching through the wall. Before, it tested the cable parked outside, which could never fail. The opening is a 13.3 × 7.8 mm rounded rectangle for a 12.5 × 7.0 mm grip. A fatter cable will not fit; measure yours.
- **Wires:** J4 pads 2 (SWDIO), 4 (SWDCLK) and 5 (GND) to the probe's GP3, GP2 and GND, short and twisted. Behind the probe there's a bar with a tunnel under it: put a small zip tie through it and around the three wires, so a pull ends there, never at the pads. A dab of hot glue over the joints at the board helps too.
- **Print:** as above, no supports. PLA is fine on the bench. For the car use ASA.

## Spider-port cap (`spider_cap.py`)

A twist-on cap for the car's spider port (DLC1). It covers the 8 pins pushed into the port and takes the cable's pull. One part, no screws: `spider-port-cap.stl`, 50.7 mm across, 53 mm tall, 42 cm³.

- Print it floor down, mouth up, no supports, one material. ASA for the car, PLA for a test.
- Thread the cable through the 7 mm hole in the floor **before** you crimp the pins.
- `python3 spider_cap.py` now ends with its own check (last run: **CAP CHECK: PASS**). It tests the cap against its own numbers: a plug the size of the port goes in, a lug follows each of the 3 tracks and only meets the click bump, the cable passes. **It cannot test the fit on the car.** The sizes were measured from another maker's cap, not from the port.
- The click bump is solid plastic. In stiff ASA it may be hard to turn past. Try the PLA print on the car first.
