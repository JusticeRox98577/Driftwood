# Getting a PCBWay quote for the Ocean Live device v0.2

PCBWay buys every part for you by manufacturer part number ("Turnkey"), including the nRF9151. Assembly is quoted by a person, usually within 1-2 working days, so you upload now and get a price later. You decide whether to order.

Files (all in this folder, `device\hw\fab`):

| PCBWay asks for | Upload |
|---|---|
| Gerber file | `ocean-live-device-gerbers-drill.zip` (the same zip as for JLCPCB) |
| BOM | `bom_pcbway.csv` (42 lines, 128 parts, every line with a manufacturer part number, the nRF9151 included) |
| Centroid / pick-and-place | `centroid_pcbway.csv` |

## 1. Board settings (pcbway.com, PCB Instant Quote, then Quick-order PCB / upload Gerber)

| Setting | Choose |
|---|---|
| Board type | Single pieces |
| Size | 86.1 × 48.1 mm (read from the Gerbers) |
| Quantity | 5 |
| Layers | 4 |
| Material | FR-4, TG150 is fine |
| Thickness | 1.6 mm |
| Min track/spacing | 6/6 mil (0.15 mm) |
| Min hole size | 0.3 mm |
| Solder mask | **Green** (the mask strips between the module's pads are 0.10 mm) |
| Silkscreen | White |
| Surface finish | **Immersion gold (ENIG)**, not HASL or OSP |
| Via process | **Tenting vias** |
| Finished copper | Outer 1 oz, inner 0.5 oz (see the stackup below) |
| Impedance control | **Yes**, see section 2 |
| Other options (gold fingers, castellated holes, edge plating) | No |

## 2. Impedance and stackup (important)

PCBWay's standard 4-layer stackup is not the same as JLCPCB's, and the antenna line was sized for this one. In the impedance/remarks box, paste:

> 4-layer, 1.6 mm. Please build this stackup or tell me your closest equivalent and the adjusted trace width:
> L1 (top) 35 µm copper / prepreg 7628, 0.2104 mm, Er 4.4 / L2 (GND plane) / core 1.065 mm, Er 4.43 / L3 / prepreg 7628, 0.2104 mm / L4 (bottom) 35 µm copper. (Same as JLCPCB JLC04161H-7628.)
> Impedance control:
> 1. 50 Ω single-ended coplanar waveguide with ground (CPWG) on L1, reference L2: trace 0.32 mm, gap 0.20 mm to the L1 ground pour. Net ANT_RF/ANT_UFL (antenna feed from U3 to J1).
> 2. 120 Ω differential on L1, reference L2: 0.20 mm traces, 0.45 mm gap. CAN pairs (not critical).

If PCBWay proposes a different stackup, send me their numbers and I'll check the antenna line before you accept.

## 3. Assembly settings

| Setting | Choose |
|---|---|
| Assembly | Yes |
| Service type | **Turnkey** (PCBWay buys all parts) |
| Board type | Single pieces |
| Assembly side | Top side only |
| Quantity | 2 (or 5) |
| Number of unique parts | 42 |
| Number of SMD parts | 128 |
| Number of BGA/QFP parts | 1 (U3 is an LGA module, X-ray needed) |
| Through-hole parts | 0 |

Upload `bom_pcbway.csv` and `centroid_pcbway.csv`.

## 4. Notes for PCBWay (paste into the order remarks)

> Turnkey assembly, top side only.
> U3 is an nRF9151-LACA-R7 LGA module (Nordic): please X-ray inspect it after reflow.
> R105, R205 and R305 are intentionally unpopulated (DNP) and are not in the BOM. Do not fit them. Their pads have no paste on purpose.
> J4 (Tag-Connect pads) and the TP test pads are copper only, no part.
> ENIG, green solder mask, tented vias.
> Please send the placement/rotation check before assembly.
> Where a listed part is unavailable, please ask before substituting.

## 5. Customs / product description

> Printed circuit board assembly (PCBA) for an IoT vehicle data logger. Prototype for product development, not for resale.

## 6. Comparing with JLCPCB

| | JLCPCB | PCBWay |
|---|---|---|
| Price | instant online | quoted by a person, 1-2 working days |
| nRF9151 | Global Sourcing or consign (not stocked at LCSC) | bought for you (turnkey) |
| Parts | LCSC part numbers (`bom_jlcpcb_with_U3.csv`) | manufacturer part numbers (`bom_pcbway.csv`) |
| Stackup | JLC04161H-7628 chosen directly | ask them to match it (section 2) |

Things you buy separately either way: an LTE antenna with a u.FL plug, 1NCE **Industrial** SIM cards, a Tag-Connect TC2030-IDC-NL cable and an SWD programmer, and the case.
