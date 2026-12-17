# Ocean Live device v0.2 - JLCPCB order files

Generated 2026-11-18 by `hw/tools/make_fab.py` from `hw/ocean-live-device.kicad_pcb` and `.kicad_sch` (KiCad 10.0.8), GPIO map rev C. The script only writes this folder when ERC and DRC are clean. It fails if R105, R205 or R305 shows up in the JLC BOM or either CPL.

**Checks at generation:**
- ERC: 0 errors, 0 warnings.
- Footprint check: 166 parts, 0 problems.
- DRC (`--schematic-parity --severity-all --refill-zones`): **0 errors, 0 unconnected, 0 parity issues**. There are 8 warnings: 5 silk over copper (cosmetic) and 3 expected `lib_footprint_mismatch` for the no-paste TX links.

## Files

| File | What |
|---|---|
| `ocean-live-device-gerbers-drill.zip` | **The upload file for JLCPCB** (16 files). It holds the Gerbers for F.Cu, In1.Cu, In2.Cu, B.Cu, both paste layers, both silk layers (mask subtracted), both mask layers, Edge.Cuts and the job file. It also holds the Excellon drill files (PTH and NPTH separate, mm, absolute) and the drill maps |
| `gerbers/` | The same files, unzipped |
| `bom_jlcpcb.csv` | JLC assembly BOM: 41 lines, 127 placements. It lists only fitted parts that have an LCSC code; DNP parts are left out |
| `cpl_jlcpcb.csv` | JLC CPL in mm, top side, with the same 127 designators. Exported with `--exclude-dnp`, then translated and filtered by kicad-happy `translate_bom_pnp.py` |
| `cpl_kicad.csv` | Raw KiCad position file (`--exclude-dnp`), for reference |
| `parts_not_placed_by_jlc.csv` | Fitted designators that JLC will not place. **U3 nRF9151** is not stocked at LCSC: use JLC Global Sourcing or consign it. **J4** (Tag-Connect) and **TP1-TP9 / TPn01-TPn02** are copper pads only, with no part |

## Board order settings

- 4 layers, 1.6 mm, stackup **JLC04161H-7628** (as in the board file). Size 86 × 48 mm (job file: 86.1 × 48.1 including the outline width).
- **Surface finish: ENIG.** U3 is an 80-pad, 0.5 mm-pitch LGA with no balls, and HASL's domed pads hurt coplanarity.
- **Solder mask: green.** The mask webs between U3's perimeter pads are 0.10 mm. That is JLC's minimum, and JLC only holds it on green.
- Min track/space 0.15/0.15 mm. Vias are 0.3 mm drill / 0.6 mm pad (power vias 0.4/0.8). No blind or buried vias. The only plated holes are vias, because every part is SMD on the top side. The NPTH holes are 4 × 3.2 mm mounting holes and the 0.99 mm Tag-Connect (J4) locating holes.
- J3, J5 and U401 are at or near the board edge, so PCBA will probably need edge rails (an order option).

## Via treatment (incl. under U3)

- **All vias are tented** (mask over the via on both sides), so choose "Tented" for vias.
- **Under U3:** 16 GND vias (0.3/0.6, tented) sit where the gaps between the nine 1.6 mm centre GND pads cross, and between pad pairs. None of them is inside a pad. Each is at least 0.33 mm (copper to copper) from the nearest GND pad. They tie the centre pads and the F.Cu pour under the module to the In1 GND plane, for RF return and heat. Two signal vias also sit under the U3 body, tented and between pads: CAN_MISO (166.75, 80.55) and CAN4_CS (166.65, 86.3). The old CAN3_SCTL via there was removed with map rev C.
- **One partial via-in-pad: C37 pad 2.** The locked GND stitching via at board (166.5, 69.0) lies mostly inside the opening of C37 pad 2. C37 is the 0402 100 nF decoupling cap for U15, and both the via and the pad are GND. About 80 % of the 0.3 mm hole is inside the pad opening, so solder can wick into it from that joint. Choose one before ordering (see "Open before ordering"):
  - (a) order **"Epoxy Filled & Capped"** vias, which also covers the near-pad vias below. Check the 4-layer price;
  - (b) move C37 or that via in KiCad and regenerate this folder;
  - (c) accept it. C37 is a local decoupling cap, and C35 also decouples 3V3_CAN nearby.
- **Near-pad vias.** These tented vias are 0.04-0.09 mm from 0402 pad openings, or overlap the pad edge by up to 0.06 mm without exposing the hole:
  - CAN1/3/4_CS next to R103/R303/R403;
  - 3V3_CAN next to C105, R107, R207, C205 and C305;
  - GND next to C19;
  - MEAS_GATE next to R5.

  All of these are on the same net as the pad. "Epoxy Filled & Capped" would remove the concern.

## Assembly notes

- **Ask for X-ray inspection of U3** (LGA; its joints cannot be seen).
- **R105, R205 and R305 are the TX-enable 0 Ω links. They are DNP on purpose and must stay unfitted.** They have:
  - no paste: F.Paste was removed from their pads, so the stencil has no apertures there;
  - no LCSC code, MPN or manufacturer;
  - "Exclude from position files" set on the board.

  They are absent from `bom_jlcpcb.csv`, `cpl_jlcpcb.csv` and `cpl_kicad.csv`. Do not add them in JLC's BOM editor. All other DNP parts are also left out of the BOM and CPL.
- **Use `cpl_jlcpcb_with_U3_corrected.csv`** (or `cpl_jlcpcb_corrected.csv` without U3). It is corrected for JLC's own footprints (2026-11-28): 21 parts were turned or offset in the original `cpl_jlcpcb*.csv` (the CAN controllers and transceivers, U15, D101-D401, Q1-Q5, U2, U7, J1); JLC's DFM fixed them on the order. Still check the DFM placement view (Order History, a few hours after ordering).
- CH4 (U401/U402) has no TX link footprint at all. U401 pin 9 is intentionally unconnected.

## Open before ordering

1. Decide on C37 pad 2 / via (166.5, 69.0): (a), (b) or (c) above.
2. Get quotes for nRF9151 Global Sourcing vs consignment, X-ray, ENIG on 4 layers, edge rails and (if chosen) Epoxy Filled & Capped.
3. Upload the corrected CPL and check JLC's DFM placement view.
