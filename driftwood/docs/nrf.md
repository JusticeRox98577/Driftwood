# The Nova nRF9151 firmware (SuperNova and Nova Light)

Status (Nov 2026): **the whole remote-command path is built**: this firmware and its bootloader
(nRF Connect SDK v3.3.5), the supervisor's transmit gate and 12 V measurement, the server
(hardware.oceanlive.org `/api/box/*`: check-ins, pairing, command relay, signed status), pairing on the
Nova screen, and the Ocean Live Android app (pair, lock / unlock / climate, status). Unit tested on
every side; **not run on hardware**.

Still missing before a command moves anything:
* **The Ocean's CAN frames** for gear and speed, and for lock, unlock and climate. Until the first two are
  identified on a car, the supervisor can't know the car is parked: it refuses every command as "not parked".
  With those and without the others it answers "not set up for this car yet". It transmits nothing either way
  (by design).
* **Latency:** the car fetches commands at its check-ins (every 15 min parked, 1 min driving). Faster
  needs a push path (e.g. LwM2M / CoAP with the modem's eDRX paging) — later.
* **Device identity:** check-ins aren't signed by the car yet (anyone who knows a device ID could post
  fake telemetry for it; commands stay safe, they are signed by the phone and checked by the car).
  Until the firmware signs them (`X-Nova-Sig`, see `hardware/src/box.ts`), **pairing a phone with a SuperNova doesn't
  work against the server**: `pair/start` needs that signature. Don't register a device key in /admin either: from
  then on the server refuses every unsigned check-in of that box. The Light pairs with its printed code and isn't
  affected.
  A modem-held device key comes with the factory provisioning.

One firmware, two builds (fw/nrf):

| Build | Board | Command | Release target |
| --- | --- | --- | --- |
| SuperNova | the nRF9151 inside SuperNova | `west build -b nrf9151dk/nrf9151/ns fw/nrf` | `nrf-nova` |
| Light | the Nova Light v0.2 board (`light/`, as ordered) | `west build -b nrf9151dk/nrf9151/ns fw/nrf -- -DFILE_SUFFIX=light -DPM_STATIC_YML_FILE=pm_static_light.yml` | `nrf-light` |

The Light's original firmware (`light/firmware`) is kept as the reference; the Light build replaces it.

## The Light build

The Nova Light is a separate box (12 V monitoring, four listen-only CAN buses, 1NCE LTE-M, no GNSS,
no screen). It plugs into a car with a Nova Flare or Quasar, or on its own. Its harness has no spare
wire, so it reaches the Flare / Quasar and the Ocean Live app through the server: the same
`/api/box/checkin` as SuperNova.

**Reused unchanged from `light/firmware`** (one copy of the source; its host tests still cover it,
`python light/firmware/tests/run_tests.py`): the 12 V measurement and divider switch, the car state
machine (awake at 13.0 V and up, self-protect), the four listen-only MCP2518FD channels (no transmit
mode exists in the driver; write guard; transceiver silent pins; fault latch), alerts, the 12 V reading
ring, the 1NCE modem rules (APN and fallback, LTE-M then NB-IoT, PSM, flight mode, no reconnect
loops), the upload scheduler with its data budget (3,000 kB a month) and crash-loop guard, and the
task watchdog. `src_light/main_light.c` is the Light's main.c with its own server protocol replaced
by the Nova check-in (`fw/lib/lightci`, ztest in `fw/tests/lightci`).

**Its check-in** carries `kind: "light"`, the 12 V, the car state (`ignition` = awake), signal, data
used and open alerts, plus the stored 12 V readings since the last one the server acknowledged (up to
200 a request, 4 requests a connection). The server answers `ack` (the last record it stored) and `t`
(its clock); only acknowledged readings are freed. When: the Light's schedule (default every 4 h
parked and 15 min awake, an upload when the car goes to sleep, alerts at once), never the SuperNova
build's every-15-minutes. Device ID: the chip's FICR ID, as SuperNova.

**Flash** (`pm_static_light.yml`, and the Light bootloader's overlay with the same addresses):

| Address | Size | What |
| --- | --- | --- |
| 0x00000 | 64 KB | Nova bootloader and its pages (locked before the firmware starts) |
| 0x10000 | 352 KB | the signed image: 0x200 header area, TF-M, the firmware |
| 0x68000 | 352 KB | staging: an update downloaded over LTE |
| 0xC0000 | 136 KB | TF-M and SDK storage |
| 0xE2000 | 24 KB | the Light's NVS (counters, calibration, data budget, APN, update progress) |
| 0xE8000 | 96 KB | the Light's 12 V reading ring (about 32 days) |

**Updates over LTE.** A check-in answer may offer the newest stable `nrf-light` release above the running
version that fits the staging area (`update: { id, v, size }`). Only while the car is awake (its DC-DC,
not the 12 V battery, pays for the radio) and within the data budget, the Light downloads the signed
`.nova` file with Range requests of 1 KB (the modem's TLS takes about 2 KB a message, headers included),
up to 128 KB or 5 minutes a check-in, so about two awake check-ins and 300 KB of data for a 180 KB file.
It is stored a 4 KB flash page at a time, the first page, with the header, last: a half-done download
never looks like an image. **Not yet done once on a real board over LTE.** Progress survives restarts.
Once complete, at the next parked reading with at least 12.2 V, it restarts. The Light's bootloader
(`fw/boot -- -DFILE_SUFFIX=light`) then installs it (`nb_stage_install`): owner-signed for the nRF9151 and
newer than the installed image, copied over the slot, checked again, and only then is the staged copy
cleared; power lost half way, it copies again at the next start; a developer's build is never replaced. If
the bootloader refuses it, or it doesn't take after two tries, the Light blocks that version. The 12 V
readings and settings are outside both areas, so they survive.

Release: sign with the version in `fw/nrf/VERSION` (the Light reports that version):
`novaboot.py sign --target nrf --version 0.1.1 build/merged.hex light-0.1.1.nova`, then upload it
with the **Nova Light (Light build)** button in /admin.

Still not covered: an image that installs but then fails (crashes, no network) is not rolled back:
the Nova bootloader has one slot. Test every Light build on a bench Light before publishing it.

**Factory:** flash the Light bootloader (`west build --no-sysbuild -b nrf9151dk/nrf9151 fw/boot --
-DFILE_SUFFIX=light` with the real owner key) and a signed image with SWD (Tag-Connect J4), then calibrate
the 12 V over RTT with a factory build (`CONFIG_OL_FACTORY_SHELL=y`): `nova cal <gain_ppm> <offset_uv>
<unix>`, `nova id` for the label.

**Not yet:** signed check-ins (the
same open item as SuperNova), settings from the server (the Light's defaults apply). A phone pairs with a Light through the 12-letter code printed inside its box (made in /admin
for the board's device ID; `POST /api/box/claim`), up to four phones.

**Server limit to watch:** every 1NCE SIM reaches the internet through a few shared NAT addresses, and
hardware.oceanlive.org allows 6,000 check-ins an hour per address (900 an hour per box) and 600 other
`/api/box/*` requests. At the Light's default schedule that is roughly 20,000 Lights per address; raise it
(in `hardware/src/index.ts`) before the fleet gets near that.

## What the SuperNova build does


| Link | Where | What |
| --- | --- | --- |
| Compute module | UARTE0, P0.26 RX / P0.27 TX = SMARC SER2, 921600, Nova link | NRF_STATUS every 2 s (LTE, signal, GNSS, network time, last check-in, paired phones, last command); phone pairing (NRF_PAIR -> NRF_PAIR_RESULT with the device ID); BOOT_ENTER (restart into the Nova bootloader for an update). Suspended while the supervisor says the compute module is off |
| Supervisor | UARTE1, P0.28 RX / P0.29 TX = supervisor USART2, 115200, Nova link | car state in (STATUS, VEHICLE, 10x a second, once a minute while the car sleeps; older than 150 s counts as unknown); checked remote commands out (TX_REQ); the gate's answer back (TX_RESULT) |
| LTE-M + GNSS | the modem | stays registered with power saving while parked; without a network it stops searching after 10 min and tries again after 1, 2, 4, then every 6 h, or when the car is switched on. A GNSS fix every 5 min with the car on, and one more when it is switched off. A crashed modem is restarted |
| Cloud | HTTPS to hardware.oceanlive.org `/api/box/checkin` (server CA in the modem, sec tag 42) | telemetry up (location, signal, gear, speed, ignition, 12 V); remote commands down. Every 15 min parked, every minute with the car on, and at once when the car is switched on or off. One that was due while there was no network goes out as soon as it is back |

## Remote commands

1. **Pairing** happens in the car: the phone's public key reaches the Nova screen through the server, the owner
   checks that the car and the phone show the same 12 characters (the start of the key's SHA-256) and approves,
   and the screen sends the key to the nRF9151 over the compute module's UART; the nRF9151 never takes a key
   over the network. Open: `pair/start` must be signed with the device key, which the nRF9151 can't do for the
   screen yet, so pairing from the car's screen is refused (403) until it can. Up to 4 phones. On the server, only the
   screen that started a pairing can see who is asking and record the answer: `pair/start` gives it a
   secret (never shown) that `pair/poll` and `pair/finish` need. A phone sending the same request again
   (for example after losing track of it) just gets the answer again; another phone can't take a used code.
   The phone's key passes through the server on its way to the car screen, so both show a check code
   (12 letters and digits from SHA-256 over the pairing code and the key). The owner approves only when they
   are the same: then the key wasn't swapped and it is their own phone that asked.
2. The phone signs a command (lock, unlock, climate on / off, lights) for this device's ID, with a
   counter and a validity window (at most 5 minutes), with **standard Ed25519** (RFC 8032), which
   Android and iOS have built in. The cloud only carries it.
3. The nRF9151 checks it (`fw/lib/novacmd`): a paired phone, this device, counter above the last one
   (saved before acting, so a reset can't make it usable again; if it can't be saved, the command is refused),
   fresh by network time.
4. It raises its half of the hardware transmit gate (TX_EN_NRF, 2.5 s) and sends TX_REQ to the
   supervisor.
5. The supervisor's gate (`nova_tx_gate`): Park, not moving, 12 V >= 12.0 V, frames configured for that
   action on this car. Only then would it raise TX_EN_SUP and transmit. A one-shot on the board ends
   transmit after ~2.2 s whatever either firmware does.

**Unpair all phones** on the car screen empties the slots on the nRF9151. Its next signed check-in says how many
phones it still knows, and the server then drops the others, so they can't read the car's status any more.
The firmware doesn't sign its check-ins yet (Device identity, above), so until it does nothing is dropped: the server
refuses unsigned check-ins from a box whose device key is registered, and an unsigned one never unpairs a phone.

## Flash (1 MB)

| Address | Size | What |
| --- | --- | --- |
| 0x00000 | 48 KB | Nova bootloader (fw/boot, 33 KB) — locked by the SPU before the firmware starts |
| 0x0C000 | 16 KB | certificate, lease, start counter, revoked serials — locked too |
| 0x10000 | 0x200 | image header (signature) |
| 0x10200 | to 0x20000 | TF-M (secure, 31.5 KB) |
| 0x20000 | 832 KB | this firmware (non-secure, 104.6 KB) |
| 0xF0000 | 64 KB | settings: paired phones, command counter |

## Build and sign

```sh
# a separate workspace: the nRF Connect SDK and the Zephyr SDK's arm-zephyr-eabi compiler
west init -m https://github.com/nrfconnect/sdk-nrf --mr v3.1.1 ncs && cd ncs
west config manifest.project-filter -- '-.*,+nrf,+zephyr,+nrfxlib,+hal_nordic,+cmsis,+cmsis_6,+mbedtls,+oberon-psa-crypto,+trusted-firmware-m,+tf-m-tests,+psa-arch-tests,+zcbor,+segger,+tinycrypt,+mcuboot,+cjson'
west update --narrow -o=--depth=1
export ZEPHYR_TOOLCHAIN_VARIANT=zephyr ZEPHYR_SDK_INSTALL_DIR=<zephyr-sdk-0.17.4>
west build --no-sysbuild -b nrf9151dk/nrf9151 Driftwood/driftwood/fw/boot -d build-boot   # bootloader (secure)
west build -b nrf9151dk/nrf9151/ns Driftwood/driftwood/fw/nrf -d build-nrf                 # TF-M + firmware
novaboot.py sign --key owner.key --target nrf --version 1.0.0 build-nrf/merged.hex nrf-1.0.0.nova
```

Both build on Nordic's nrf9151dk definition with the SuperNova pins in overlays; a SuperNova board
definition comes with the first boards. At the factory: the bootloader and the first signed image with
a J-Link, the server's CA certificate into the modem (sec tag 42), and the SIM.
