# Pico meter

An RP2040-Zero as a 4-channel 0–3.3 V voltmeter and a continuity tester, for checking the Nova
Light's J4 debug pads without a multimeter. Readings come over USB serial once a second.

| Pico pin | Use |
| --- | --- |
| GND | the board's ground: connect it first |
| GP26 (A), GP27 (B), GP28 (C), GP29 (D) | voltage inputs, **0–3.3 V only** (never 5 V or 12 V) |
| GP14 + GP15 | continuity leads, unpowered board only: "CONNECTED" and a blue LED when joined |

Each input is read with no pull, with the RP2040's pull-up and with its pull-down. If the pulls move
it by more than 1 V it is reported FLOATING (touching nothing, or an unpowered pin). A powered rail,
or a pin with a strong pull such as the nRF's SWDIO pull-up or SWDCLK pull-down, stays put.

Build it with the [Pico SDK](https://github.com/raspberrypi/pico-sdk) (there is no ready-made file here), from this folder:

```
PICO_SDK_PATH=~/pico-sdk cmake -B build && cmake --build build
```

Flash `build/pico_meter.uf2` (hold BOOT, plug in, copy to RPI-RP2), then on Windows:
`powershell -ExecutionPolicy Bypass -File read-meter.ps1`.

Nova Light J4 check (Light on 12 V, meter GND to J4 pad 5 or J5 pin 2):

| Meter | J4 pad | Healthy |
| --- | --- | --- |
| A | 1 (3V3) | HIGH, ~3.3 V |
| B | 3 (NRESET) | HIGH (low = chip held in reset) |
| C | 2 (SWDIO) | HIGH, not floating (the nRF's pull-up) |
| D | 4 (SWDCLK) | LOW, not floating (the nRF's pull-down) |
