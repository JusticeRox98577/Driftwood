# Nova Light bring-up: every command

For the Nova Light v0.2 boards as ordered, on the Windows PC (PowerShell). Do the sections in order.
Paths used below (change them if yours differ):

| What | Where |
| --- | --- |
| This repository | `C:\nova` |
| Your signing keys (never in a repository, keep a backup offline) | `C:\nova-keys` |
| Build outputs | `C:\nova-build` |
| nRF Connect SDK v3.3.5 (already installed) | `C:\ncs\v3.3.5` |
| Your original Light firmware build (already used) | `C:\path\to\light\firmware` |

## 0. Once: the PC

PowerShell splits a `-D…` argument that has a `:` or `.` in it, so every one below is in single quotes.

```powershell
git clone <this repository URL> C:\nova
mkdir C:\nova-keys, C:\nova-build

# west and python from the SDK's toolchain, in every new PowerShell window:
function west     { & C:\ncs\bin\nrfutil.exe sdk-manager toolchain launch --ncs-version v3.3.5 -- west @args }
function ncspy    { & C:\ncs\bin\nrfutil.exe sdk-manager toolchain launch --ncs-version v3.3.5 -- python @args }
function novaboot { ncspy C:\nova\fw\tools\novaboot.py @args }

ncspy -m pip install pymonocypher        # once: the signing tool needs it
cd C:\ncs\v3.3.5                          # west builds run from the SDK folder
```

The probe (RP2040-Zero with debugprobe, wired to J4) and probe-rs are set up as in
`light/firmware/FLASHING.md`. The chip name is `nRF9151_xxAA`.

## 1. Once: your real keys (before flashing any board for keeps)

```powershell
cd C:\nova-keys
novaboot keygen owner        # owner.key (SECRET: signs all firmware) + owner.pub
novaboot keygen lease        # lease.key (SECRET: lease renewals/revocations, goes on the server) + lease.pub
Get-Content owner.pub        # 64 hex digits: public, safe to share
```

Back up `C:\nova-keys` to two offline places (a USB stick in a drawer, a password manager).
**The bootloader can't be changed over the air:** a board flashed with a bootloader built on these
keys accepts only firmware signed with `owner.key`, for good. Lose `owner.key` and those boards can only
be updated by cable again.

Then the server needs them:

1. `OWNER_PUB`: send me the contents of `owner.pub` (it's public) and I'll put it in
   `hardware/wrangler.jsonc` in Fisker-Ocean-Apps. Until then /admin refuses every release upload.
2. `LEASE_KEY` (secret): in Fisker-Ocean-Apps, `cd hardware`, then
   ```powershell
   npx wrangler secret put LEASE_KEY     # paste the contents of C:\nova-keys\lease.key
   ```
   (or Cloudflare dashboard, Workers, ocean-live-hardware, Settings, Variables and secrets, add a secret).

## 2. Build everything (each time the code changes)

```powershell
cd C:\ncs\v3.3.5
git -C C:\nova pull

# the Light bootloader, with YOUR keys (TEST keys are only for the bench)
west build --no-sysbuild -p always -b nrf9151dk/nrf9151 -d C:\nova-build\boot-light C:\nova\fw\boot -- `
  '-DFILE_SUFFIX=light' '-DNOVA_OWNER_PUB=C:/nova-keys/owner.pub' '-DNOVA_LEASE_PUB=C:/nova-keys/lease.pub'

# the Light build of the Nova firmware
west build -p always -b nrf9151dk/nrf9151/ns -d C:\nova-build\light C:\nova\fw\nrf -- `
  '-DFILE_SUFFIX=light' '-DPM_STATIC_YML_FILE=pm_static_light.yml'

# the same with the factory shell (calibration), never shipped
west build -p always -b nrf9151dk/nrf9151/ns -d C:\nova-build\light-factory C:\nova\fw\nrf -- `
  '-DFILE_SUFFIX=light' '-DPM_STATIC_YML_FILE=pm_static_light.yml' '-DEXTRA_CONF_FILE=light_factory.conf'

# sign both with the version in C:\nova\fw\nrf\VERSION (0.1.0 now)
novaboot sign --key C:\nova-keys\owner.key --target nrf --version 0.1.0 C:\nova-build\light\merged.hex C:\nova-build\light-0.1.0.nova
novaboot sign --key C:\nova-keys\owner.key --target nrf --version 0.1.0 C:\nova-build\light-factory\merged.hex C:\nova-build\light-factory-0.1.0.nova
```

Files you'll flash: `C:\nova-build\boot-light\zephyr\zephyr.hex` (bootloader),
`C:\nova-build\light-factory-0.1.0.nova` and `C:\nova-build\light-0.1.0.nova` (firmware).

## 3. First board: check the hardware with your original Light firmware

The board was designed around this firmware, so it tells a board fault from a software one.

```powershell
probe-rs erase --chip nRF9151_xxAA --allow-erase-all     # only if probe-rs says the chip is locked
probe-rs download --chip nRF9151_xxAA C:\path\to\light\firmware\build\merged.hex
probe-rs reset --chip nRF9151_xxAA
probe-rs attach --chip nRF9151_xxAA C:\path\to\light\firmware\build\firmware\zephyr\zephyr.elf
```

## Harness (spider port only, no OBD)

JST GH 11, colors as built. Pin 1 is on the left looking at the plug from the wire side, latch on top
(the small triangle on the housing). Twist each CAN pair (4+5, 6+7, 8+9, 10+11), about one twist per inch.

| Pin | Wire | Goes to |
|---|---|---|
| 1 | Red | Fuse tap on an always-on fuse (live with the car off), 1-2 A inline fuse near the tap |
| 2 | Black | Main ground: chassis ground stud or bolt |
| 3 | Black | Same ground point as pin 2 |
| 4 / 5 | Yellow / Green | Spider 1 / 2, EV CAN-H / L |
| 6 / 7 | Orange / Blue | Spider 3 / 4, Thermal |
| 8 / 9 | White / Gray | Spider 9 / 10, Body |
| 10 / 11 | Purple / Brown | Spider 17 / 18, Inverter |

Before the first plug-in: red to TP1 beeps (no power applied), red to black does not, no CAN wire to anything
else. In the car, awake: each CAN-H reads about 2.5-3.5 V to ground and CAN-L about 1.5-2.5 V; H below L
means the pair is swapped (the spider pinout is not verified on the car yet).

Check, with the 12 V adapter on J5 pin 1 (ground on pins 2/3), then in the car:

- [ ] Logs appear (RTT) and it measures the 12 V within about 0.1 V of the meter.
- [ ] Sleep current at the R8 link (TP1/TP2): about 13-15 µA, under 20 µA.
- [ ] In the car, switched on (its 12 V goes above 13.0 V): it reports the car awake and powers the CAN side; switched off: CAN off within about a minute.
- [ ] Scope the transceivers' S pins (CH1-3) through power-up, CAN on, CAN off, power-down: never low.
- [ ] In the car (spider-port harness): frames counted on each channel while the car is on.
- [ ] With the 1NCE SIM: it registers (LTE-M, or NB-IoT) within the first search.

## 4. Each board: flash the Nova setup

```powershell
probe-rs erase --chip nRF9151_xxAA --allow-erase-all
probe-rs download --chip nRF9151_xxAA C:\nova-build\boot-light\zephyr\zephyr.hex
probe-rs download --chip nRF9151_xxAA --binary-format bin --base-address 0x10000 C:\nova-build\light-factory-0.1.0.nova
probe-rs reset --chip nRF9151_xxAA
```

(The firmware goes in as the signed `.nova` file at 0x10000, header and all. Flashing `merged.hex`
alone leaves no header, so the bootloader would refuse to start it. If your probe-rs version names the
options differently: `probe-rs download --help`.)

## 5. Each board: calibrate the 12 V and note its ID

You need a multimeter. Open the board's shell:

```powershell
probe-rs attach --chip nRF9151_xxAA C:\nova-build\light-factory\nrf\zephyr\zephyr.elf
```

Type, at the `uart:~$` prompt:

```
nova id                 # 24 hex digits: write it on the board's label (the ID /admin shows)
```

**With the 12 V adapter (one point):** measure the adapter's voltage at J5 pin 1 to ground with the
meter, and type it in mV (e.g. 12.14 V on the meter = 12140):

```
nova cal1 12140
nova read               # should now match the meter within about 10 mV
```

**Better, in the car (two points):** meter between the harness's red wire (J5 pin 1, at the fuse tap) and its
black wire (pin 2, at the ground point).

```
nova point 1 12620      # car off and parked: the meter's mV
nova point 2 14180      # car switched on (DC-DC charging): the meter's mV; this stores it
nova read
```

Make the box code (the owner pairs their phone with it): hardware.oceanlive.org/admin, Nova boxes,
**Box code for a Nova Light**, paste the ID from `nova id`, **Make the code**. Print it and put it in
the box with the board. It's shown only once; making another one stops the first working.

Then put the normal firmware over the factory one (the calibration is kept):

```powershell
probe-rs download --chip nRF9151_xxAA --binary-format bin --base-address 0x10000 C:\nova-build\light-0.1.0.nova
probe-rs reset --chip nRF9151_xxAA
```

## 6. Each board: first check-in

```powershell
probe-rs attach --chip nRF9151_xxAA C:\nova-build\light\nrf\zephyr\zephyr.elf
```

Look for `check-in: result 0` in the log (the first network search can take up to 10 minutes). Then
hardware.oceanlive.org/admin, **Nova boxes**: the board shows as **Nova Light** with its ID, 12 V and
signal. `result 8` = registered but HTTPS failed (certificates or the network); `result 9` = no network.

## 7. Once: test an update over LTE (on one bench board)

```powershell
# 1. raise the version: in C:\nova\fw\nrf\VERSION set PATCHLEVEL = 1
cd C:\ncs\v3.3.5
west build -p always -b nrf9151dk/nrf9151/ns -d C:\nova-build\light C:\nova\fw\nrf -- `
  '-DFILE_SUFFIX=light' '-DPM_STATIC_YML_FILE=pm_static_light.yml'
novaboot sign --key C:\nova-keys\owner.key --target nrf --version 0.1.1 C:\nova-build\light\merged.hex C:\nova-build\light-0.1.1.nova
```

2. hardware.oceanlive.org/admin, Releases, **nRF9151 · Nova Light (Light build)**, upload
   `light-0.1.1.nova` on the **stable** channel.
3. In the car, switched on, for two check-ins (15 minutes apart): the log shows
   `update 65537 offered`, then `update 65537 downloaded`.
4. Switch the car off (parked, about 12.6 V): at the next reading it logs `restarting to install update 65537`,
   restarts, and /admin shows firmware 0.1.1.

A bench board on its last firmware never needs the cable again after this.

## 8. Boards that leave your hands: close the debug port

The very last step, after calibration and the first check-in, and **not on a bench board**: afterwards probe-rs can't
attach any more. Only `probe-rs erase --allow-erase-all` opens the chip again, and that wipes everything (bootloader,
firmware, calibration, device key). No firmware does this step for you. It writes 0 (Protected) to
UICR.APPROTECT and UICR.SECUREAPPROTECT; both writes need the flash controller in write mode. The registers are
from Nordic's nrf9120.h; **[verify the whole step on one board first]**.

```powershell
probe-rs write b32 --chip nRF9151_xxAA 0x50039504 1      # NVMC CONFIG: write enable
probe-rs write b32 --chip nRF9151_xxAA 0x00FF802C 0      # UICR SECUREAPPROTECT = Protected
probe-rs write b32 --chip nRF9151_xxAA 0x00FF8000 0      # UICR APPROTECT = Protected
```

Then take the 12 V away and give it back (the setting counts from the next start), and check both:

* `probe-rs attach --chip nRF9151_xxAA ...` must now **fail** (chip locked).
* The board must still check in: /admin shows a new check-in after the restart.

A board where the probe still attaches must not be shipped.

## 9. Your own board only: the research build

To map the car's CAN networks (gear, doors, battery, speed) from your own car, there is a research
build of the same firmware: `'-DEXTRA_CONF_FILE=light_research.conf'`. It only listens. How to build it,
run a capture and read it on the PC: [light-research.md](light-research.md).

## If something goes wrong

| Symptom | What to do |
| --- | --- |
| probe-rs can't find the probe or the chip | Check J4 wiring (SWDIO GP3, SWDCLK GP2, GND), the board powered from 12 V, J4 pin 1 NOT connected |
| Nothing in the log after the Nova setup | The bootloader is refusing the image: was it signed with the owner key the bootloader was built with? Reflash both from section 4 |
| `result 9` for a long time | SIM seated and activated in the 1NCE portal? Antenna on the u.FL? |
| /admin upload says OWNER_PUB isn't set | Section 1, step 1 |
| The update never installs | Check the logs for `blocked`; the 12 V must be at least 12.2 V while parked |
| No car handy for the awake / update tests | A 12 V adapter can't go above 13 V, so the board never sees the car "on": these two need the car |
