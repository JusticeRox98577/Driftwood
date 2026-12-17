# Building and flashing the Ocean Live device

## Build (on this PC)

nRF Connect SDK **v3.3.5** is installed in `C:\ncs` (toolchain via `C:\ncs\bin\nrfutil.exe sdk-manager`).

```powershell
cd C:\ncs\v3.3.5
C:\ncs\bin\nrfutil.exe sdk-manager toolchain launch --ncs-version v3.3.5 -- west build -p always -b nrf9151dk/nrf9151/ns -d C:\path\to\light\firmware\build C:\path\to\light\firmware
```

Output: `build\merged.hex`, which holds TF-M and the app together. Flash this one file.

First clean build (2026-11-20): app **125 KB of 520 KB flash (24 %)**, RAM **86 KB of 151 KB (56 %)**, no warnings in our code. The board pins come from `boards/nrf9151dk_nrf9151_ns.overlay` (GPIO map rev C).

## Programmer: RP2040-Zero (or Pico) as a debug probe

One-time setup:
1. Hold **BOOT**, plug the Zero into USB, and copy **`debugprobe_on_pico.uf2`** onto the drive that appears (Raspberry Pi `debugprobe` GitHub releases page; not the plain `debugprobe.uf2`, which is for the Raspberry Pi Debug Probe hardware). The Pico build works on the Zero, except for its LED. The Zero then shows up as a CMSIS-DAP probe.
2. Install probe-rs:
   ```powershell
   irm https://github.com/probe-rs/probe-rs/releases/latest/download/probe-rs-tools-installer.ps1 | iex
   ```
3. Find the chip name probe-rs uses:
   ```powershell
   probe-rs chip list | findstr /i 9151
   ```

## Wiring (soldered wires on J4 to Dupont jumpers)

| J4 pad | Signal | RP2040-Zero |
|---|---|---|
| 1 | 3V3 | **not connected** (never join the two 3V3 supplies) |
| 2 | SWDIO | GP3 |
| 3 | NRESET | not needed at first |
| 4 | SWDCLK | GP2 |
| 5 | GND | GND |

Power the board from the 12V adapter through the harness: J5 pin 1 = +12V, pins 2/3 = ground. The adapter's screw-terminal jack is marked +/−.

## Flash

```powershell
probe-rs download --chip nRF9151_xxAA C:\path\to\light\firmware\build\merged.hex
probe-rs reset --chip nRF9151_xxAA
```
The chip name `nRF9151_xxAA` is confirmed in probe-rs (2026-11-24).

**If probe-rs says the chip is locked (access port protection):** erase it once, then flash again.
```powershell
probe-rs erase --chip nRF9151_xxAA --allow-erase-all
```
This wipes the app flash only. The modem firmware lives in the modem's own flash and is not touched.

## Logs

The firmware logs over SEGGER RTT (there is no UART on this board). With the probe connected:
```powershell
probe-rs attach --chip nRF9151_xxAA C:\path\to\light\firmware\build\firmware\zephyr\zephyr.elf
```

## Not verified yet

- probe-rs + debugprobe on the nRF9151 has not been tried on this board. If it can't connect, use a Nordic DK (J-Link) through its Debug out port, with `nrfutil device program`.
- The build targets the nRF9151 DK board with our pin overlay, not a custom board definition. That's fine for now; a custom board file is a later cleanup.
- Root CAs in `certs/` were taken from Mozilla's root store (certifi 2026.10.23). Their SHA-256 fingerprints are printed in the build notes. Check them against the CAs' sites before a release.
