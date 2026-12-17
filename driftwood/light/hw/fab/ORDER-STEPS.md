# Ordering the Ocean Live device v0.2 at JLCPCB, step by step

Everything is in this folder (`device\hw\fab`). You place and pay for the order yourself; nothing here orders anything.

## 1. Upload the board

1. Go to jlcpcb.com, sign in, click **Order now** (or **Instant Quote**).
2. Click **Add gerber file** and pick **`ocean-live-device-gerbers-drill.zip`**.
3. It should read the board as **4 layers, 86.1 × 48.1 mm**. If the picture looks wrong, stop and tell me.

## 2. PCB settings

| Setting | Choose |
|---|---|
| Base material | FR-4 |
| Layers | 4 |
| Dimensions | leave as detected (86.1 × 48.1 mm) |
| PCB Qty | 5 (the minimum) |
| Product type | Industrial/Consumer electronics |
| Different design | 1 |
| Delivery format | Single PCB (if the assembly step later asks for edge rails, choose them there) |
| PCB thickness | 1.6 mm |
| PCB color | **Green** (needed: the solder-mask strips between the module's pads are at JLC's minimum, which only green holds) |
| Silkscreen | White |
| Surface finish | **ENIG** (gold; needed for the fine-pitch module) |
| Outer copper weight | 1 oz |
| Inner copper weight | 0.5 oz |
| Impedance control / Specify layer sequence | **Yes, stackup JLC04161H-7628** (the antenna line and CAN pairs were sized for it) |
| Via covering | **Tented** (or **Epoxy Filled & Capped**, see "C37" below) |
| Min via hole size/diameter | leave the default (vias are 0.3 mm holes, 0.6 mm pads) |
| Board outline tolerance | ±0.2 mm (regular) |
| Confirm production file | Yes (they show you the processed files before making it) |
| Mark on PCB / Remove order number | your choice (removing it may cost a little) |
| Gold fingers, castellated holes, edge plating | No |

**C37:** one small capacitor (C37) has a via under part of its pad. For these first prototypes it's fine to leave it (Tented). If **Epoxy Filled & Capped** is cheap on the quote, pick it: it removes that worry and a few others.

## 3. Assembly settings

1. Turn **PCB Assembly** on.
2. Settings:
   | Setting | Choose |
   |---|---|
   | PCBA type | **Standard** (the module needs X-ray and a sourced part) |
   | Assembly side | Top side |
   | PCBA Qty | 2 (or all 5) |
   | Tooling holes | Added by JLCPCB |
   | Confirm parts placement | **Yes** (you get a picture to check every part's position and rotation) |
   | Edge rails / fiducials | Added by JLCPCB, if offered (three parts sit near the edge) |
   | X-ray inspection | **Yes**, if shown. Otherwise write "Please X-ray U3 (LGA module)" in the order remarks |
3. Click **Next**, then upload:
   - **Bill of Materials:** `bom_jlcpcb_with_U3.csv`
   - **Pick and place (CPL):** `cpl_jlcpcb_with_U3.csv`
   (The "with_U3" files include the cellular module U3. The plain ones leave it out.)
4. Click **Process BOM & CPL**.

## 4. Parts page

- Almost every line should match a part automatically (green tick).
- **U3, nRF9151-LACA-R7** will show as out of stock. Use **Global Sourcing** (JLC buys it for you; adds a few days and a fee) or choose **consign** if you'd rather buy the modules yourself (DigiKey, Mouser) and post them to JLC. Don't proceed without it, or the boards come without the module.
- **R105, R205, R305 are not in the list on purpose.** They are the transmit links and must stay unfitted. Don't add them.
- J4 and the TP test pads are just copper. No part needed.
- If any other line shows "no match" or "shortage", stop and tell me which.

## 5. Placement check

On the next page JLC shows the parts on the board.

- Check that each part sits on its pads and faces the right way, especially:
  - the cellular module U3: its pin-1 dot matches the board's pin-1 mark;
  - the SIM holder J3: card slot facing the board edge;
  - the power chip U1 and the 3-pin transistors (SOT-23 / SOT-89);
  - the CAN chips U101-U401 (SOIC).
- If one is rotated, rotate it there (JLC lets you fix it on that page), or send me a screenshot.

## 6. Order

Review the quote and pay. Things you buy separately (not from JLC):
- an LTE-M antenna with a u.FL plug (the board has a u.FL socket, J1);
- the 1NCE SIM card;
- a Tag-Connect TC2030-IDC-NL cable and an SWD programmer (for example the nRF9151 DK) to load the firmware;
- the case.

Expected per-device cost at 100 units: about $53-56 (well under the $100 cap). The first 5-board prototype order costs more per board because of setup fees.
