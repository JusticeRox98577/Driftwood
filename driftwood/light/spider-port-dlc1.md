# Fisker Ocean spider port (DLC1): pinout and how the device could use it

Source: pinout image sent by the owner on 2026-11-16, origin not stated. It is **not verified** on a car yet.

DLC1 is a 24-pin connector under the dash, left of the steering wheel. It has 12 CAN buses and **no 12V or ground pins listed**. "Px-6 / Px-14" is where each bus comes out on the spider breakout cable: 12 OBD-style plugs, each with CAN-H on pin 6 and CAN-L on pin 14.

| Bus | DLC1 CAN-H / CAN-L | Breakout plug |
|---|---|---|
| EV | 1 / 2 | P1 |
| Thermal | 3 / 4 | P2 |
| Chassis | 5 / 6 | P3 |
| Brake | 7 / 8 | P4 |
| Body | 9 / 10 | P5 |
| Infotainment | 11 / 12 | P6 |
| Infotainment 2 | 13 / 14 | P7 |
| Telematics | 15 / 16 | P8 |
| Inverter | 17 / 18 | P9 |
| ADAS | 19 / 20 | P10 |
| BBUS | 21 / 22 | P11 |
| FC | 23 / 24 | P12 |

### Second image (owner, 2026-11-16): round connector face

A screenshot from a video shows a **round 31-position connector** face. Four positions are colored:

| Position | Colour in the image |
|---|---|
| 4 | blue/black |
| 12 | blue |
| 13 | red/white |
| 14 | red |

**This conflicts with the table above:**
- The table lists 24 pins; the image shows 31 positions.
- In the table, those four pins are thermal CAN-L (4), infotainment CAN-L (12) and infotainment-2 CAN-H/L (13/14). The colors suggest something else, perhaps power/ground plus one CAN pair for a particular product's harness.

**Owner clarified (2026-11-16):** the round 31-position connector *is* the spider port. The 24-pin list covers positions 1-24; positions 25-31 are not used, or at least not listed. So the two images agree, and the list is the working pinout. Still unknown:
- whether any of 25-31 carry 12V or ground (assume not until measured);
- what the colored wires on 4/12/13/14 are in the video;
- whether the drawing shows the car's socket or the mating plug, which matters for mirrored numbering when building a cable.

## What it means for the device

- **Power still comes from the OBD port.** DLC1 has no 12V. Wire the device's power pads (pin 16 = always-on 12V, pins 4/5 = ground) to an OBD plug and its CAN pads to one DLC1 bus. The board's wire pads (P1: 16, 4, 5, 6, 14) already allow this split harness, so the layout needs no change.
- **There's one CAN channel, picked by the harness.** For the app's data (battery, charging), the likely bus is EV (pins 1/2). The body bus (9/10) likely carries the body controller (BCM) data. Which ECU sits on which bus is **not verified**.
- **Listen-only on DLC1.** These are the car's internal buses with no gateway in between. The device must never transmit there: keep the TX link unfitted and use listen-only mode. Fault-code reads and the app's UDS requests stay on the OBD port.
- **No termination.** The board has no 120 Ω CAN termination resistor. Keep it that way, because the bus is already terminated in the car.
- **Still to find out:**
  - the DLC1 mating plug: most likely Deutsch HDP26-24-31PE (see the corrections below), not yet checked;
  - each bus's bit rate and whether it is CAN FD;
  - whether broadcasts stop when the car sleeps;
  - which ECUs are on which bus.

  Listen-only captures (plan test 3) answer most of this.
- **Install:** reaching DLC1 means removing trim, and a split cable is fussier than plugging in. Keep the OBD port as the default install for buyers, with DLC1 as an advanced option.

## Spider port contacts (owner measured, 2026-12-09)

The holes in the car's spider port are **about 1.6 mm**: Deutsch **size 16** contacts. The harness pushes **pins**
(male) into the port, as the Pulse harness does:

- Pin, solid, size 16: **Deutsch 0460-202-16141** (16-20 AWG). Stamped alternative: 1060-16-0122.
- Crimp tool: Deutsch HDT-48-00 (solid contacts).
- Wire: 20 AWG twisted pairs (24 AWG Cat5e is too thin for a size 16 crimp without doubling).
- Nova Box harness: 4 pins (IBUS1 11/12, IBUS2 13/14) + the twist-lock cap (enclosure/spider_cap.py) + the twisted
  pairs to J1 on the add-on board; 12 V from the fuse tap in the same harness.
