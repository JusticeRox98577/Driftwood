# Hand-routing the last connection

Board: `device\hw\ocean-live-device.kicad_pcb` (open `ocean-live-device.kicad_pro` in KiCad 10).
State when this guide was made (2026-11-18 01:05): 0 rule errors, 0 schematic mismatches, 1 open connection (CAN2_SCTL). The 5 silkscreen warnings are cosmetic.
Backups:
- `device\hw\autoroute\before-finish2.kicad_pcb`: just before the last automatic pass (2 open connections).
- `device\hw\autoroute\before-finish.kicad_pcb`: the round before that (6 open connections).

The automatic runs check for KiCad's lock file and leave the board alone while you have it open.

What the last automatic pass did (CAN1_SCTL is now routed):
- **CAN1_SCTL:** routed from U3 pad 69 to R108. Its path is a short In2 hop over the 5V0 track, then bottom copper west. It crosses the CAN_SCK_C line on top at y 78.2, then goes on the bottom to R108.
- **CAN2_CS:** its via near U3 moved to (164.2, 81.8). Its long In2 run through the 3V3_CAN power area was replaced by a short In2 hop plus top and bottom copper.
- **CAN_MISO:** its 9 mm In2 diagonal through the 3V3_CAN area is now on the bottom layer.
- **CAN1_INT:** part of its bottom run moved from y 82.55 to y 83.0 to make room.
- No parts moved. No locked copper touched.
- Still to clean up: two short In2 pieces (FLASH_CS near R26, about 6 mm, and a 1.8 mm CAN_MISO tail near (159, 83.8)) still run inside the 3V3_CAN In2 area. They are connected and pass DRC. They only break the house rule of keeping In2 signals in the ground area.

Maps in this folder:
- `map_overview.png`: the whole area, the open connection as an orange line with its number.
- `map_u3.png`: close-up of the cellular module U3 with its pad numbers.
- `routed_3d_top.png`: 3D view of the board as it is now.

Red = top copper (F.Cu), blue = bottom copper (B.Cu), grey = vias, orange = still to route.
The maps don't draw the inner layers, so a few vias near U3 have short In2 hops you can't see there.
Coordinates are the X/Y KiCad shows in the status bar at the bottom (absolute, mm).

## 1. Set up KiCad once

1. Open the project, then the PCB Editor.
2. Track width: in the top toolbar's track-width list pick **Use netclass width** (0.15 mm for these signals). Vias come from the net class too (0.3 mm hole, 0.6 mm pad).
3. Route → **Interactive Router Settings** → mode **Walk around**. It goes around existing copper instead of pushing it; the critical tracks (power, antenna, CAN pairs) are locked anyway.
4. To see better: in the Appearance panel on the right, untick **In1.Cu** and **In2.Cu** (the inner ground and power layers). Leave F.Cu, B.Cu, pads and ratsnest on.
5. Hover a pad and press the backtick key (`` ` ``) to highlight its whole net; press it again on empty space to clear.

## 2. How to route one connection

1. Press **X**, click the start pad.
2. Move toward the other end. Click to fix each corner. **/** flips the corner direction.
3. Blocked on this layer? Press **V**: a via drops and you continue on the other layer. Use only top and bottom, never In1 or In2.
4. Click the other end (the pad). The orange ratsnest line disappears.
5. **Backspace** undoes the last segment while routing, **Esc** cancels, **Ctrl+Z** undoes a finished track.
6. After each connection: press **B** (refill zones), then Inspect → **Design Rules Checker** → Run DRC. The open count should drop and no new errors should appear. **Ctrl+S** often.

Rules of thumb for this board:
- U3's pads are 0.5 mm apart and a via is 0.6 mm wide, so leave each pad in a straight line for about 1-2 mm before bending.
- A wide bottom-layer power track (5V0, 0.9 mm, locked) runs north-south just left of U3 at x 162.6. Cross it on the top layer.
- The locked CAN_SCK_C line runs north-south at x 143.67. It is on the bottom from y 74.65 to 91.2, except y 82.7-84.5, where it is on top. Cross it on top; the free heights are given in section 3.
- These are slow control lines (the CAN transceivers' silent-mode pins). Length doesn't matter; any path that gets there is fine. Keep away from the antenna area to the right of U3 and from the CAN pairs near the harness connector on the left.
- Tracks and vias you may move or reroute are the unlocked ones (the router's newer CAN control lines). Locked ones (power, ground, antenna, CAN pairs, SPI clock) stay put.

## 3. The open connection

It leaves U3's left edge (x = 165.88) and goes west to the 1 kΩ resistor beside the CAN2 transceiver. It is number 1 on the maps; the earlier lists called it #11. CAN1_SCTL (#8) is done.

| # | Net | From | To | Hint |
|---|---|---|---|---|
| 1 | CAN2_SCTL | U3 pad 73 (165.88, 83.25) | R208 pad 1 (133.09, 90.45) | See the notes below the table. |

**Getting out of U3**
- Leaving pad 73 west on top at y 83.25 runs straight into the CAN_MISO via at (163.9, 83.25).
- The CAN2_INT via (163.9, 82.5) and the CAN3_CS via (163.9, 84.0) sit on either side, 0.15 mm apart.
- All the U3 west-side lines cross the 5V0 track on In2, and the ground strip there is full. Its lanes are CAN1_SCTL y 80.8, CAN2_CS 81.425, CAN2_INT 82.5, CAN_MISO 83.25, CAN3_CS 84.0 and CAN3_INT 84.4.
- Lower down, VBAT_SENSE (top, y 85.65) and CAN4_INT (top, y 86.2) close the next lane.
- A via just inside U3's pad ring fits, but its bottom side is boxed in. The 5V0 track at x 162.6 is on one side, CAN_MISO's bottom diagonal from (166.75, 80.55) to (163.9, 83.25) on the other.

**Just west of the 5V0 track**
- The battery-sense divider fills this height: R2 (161.0, 82.85), C9 (161.0, 84.05) and TP6 (160.3, 85.65).
- One attempt nudged R2 up 0.22 mm, C9 down 0.2 mm and TP6 down 0.2 mm. That opened one via spot at (161.6, 83.45) and stayed DRC clean, but its only bottom exit is a one-track channel between CAN1_INT and the CAN2_INT via (159.3, 83.25). That attempt is in `autoroute\finish2-P`; it did not route this line.

**What would free it**
- Take CAN_MISO's U3 connection off the (163.9, 83.25) via and its In2 lane.
  - Today CAN_MISO runs from U3 pad 67 (165.88, 80.25) through the via at (166.75, 80.55) and a bottom diagonal to that via. It then hops on In2 to (158.3, 83.35) and joins the CAN chips' MISO trunk at x 155.5.
  - U15 (pad 2 at (161.5, 71.4)) is already joined to that trunk by a separate loop through (146.3, 73.9).
  - So if pad 67 went north to U15, for example through the In2 ground channel at about x 166.5 between VBAT_SENSE (x 165.95) and LED_N (x 167.08), the whole U3-side piece could be removed.
- That frees both the via spot in front of pad 73 and the In2 lane at y 83.25 for CAN2_SCTL. It also removes the CAN_MISO tail that is still inside the 3V3_CAN area.
- Tell me if you'd rather I do it.

**The west end**
The locked CAN_SCK_C line (x 143.67) has to be crossed on top:
- y 78.0-78.3 is now used by CAN1_SCTL (y 78.2).
- y 79.2-79.7 is still free, under U101's body between its pin rows.
- y 87.8-88.2, the gap between U101 and U201 nearest to R208, is currently sealed by the CAN2_INT via (144.35, 87.3), its bottom run at x 144.35 and the CAN2_OSC2 diagonal. Those are unlocked and could be shifted.

If it simply won't fit, leave it and tell me. A small part move or a different via spot usually fixes it.

## 4. When you're done

Run DRC: 0 errors and 0 unconnected is the goal (the 5 silkscreen warnings are cosmetic). Save, close KiCad, and tell me. I'll then:
1. check the board;
2. put the 3D models on it;
3. run the two reviews (layout/manufacturing and EMC/RF/safety);
4. make the JLCPCB files.
