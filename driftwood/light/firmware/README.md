# Ocean Live device firmware (nRF9151)

Firmware for the Ocean Live cellular add-on (board v0.2: nRF9151, 12V sense on AIN6 (P0.19), four listen-only MCP2518FD CAN FD channels, 8 MB log flash). It follows `../design-v0.1.md` and the device-server contract in `../protocol-v1.md`.

**Status (2026-11-16):** written, not yet built with the nRF Connect SDK (the SDK is not installed on this PC). The device logic is plain C99 and is compiled and unit tested on the PC. The Zephyr part has only had a syntax check against stand-in headers; it needs a real NCS build and bench time (see "Not verified").

**1NCE review (2026-11-18):** the SIM is 1NCE. The firmware now sets the 1NCE APN (with a fallback for the other 1NCE platform), allows NB-IoT where 1NCE has no LTE-M, backs off when there is no network, switches the radio off when the registration is lost between check-ins, keeps the PDN while the car is awake if PSM is refused (1NCE No-Harm-to-Network), counts 1NCE's per-session rounding, and has a data-budget model with a lifetime check. See "1NCE SIM".

## What it does

- Measures the 12V battery on its own schedule (5 min asleep, 1 min awake by default), with the divider switched on only for the 25 ms reading.
- Detects whether the car is awake from the 12V level (DC-DC charging at 13.0 V or more), flags resting readings (asleep for 30 min or more) and enters self-protect below the cutoff.
- Raises low-voltage (warning, critical) and fast-drop alerts with 200 mV hysteresis, and triggers at most one alert upload per alert type per 6 hours.
- Uploads summaries over LTE-M with PSM (NB-IoT only where no LTE-M cell is found) on a 1NCE SIM (APN `sensor.net`, falling back to `iot.1nce.net`): HTTPS to `api.oceanlive.org`, CBOR frames with a per-device HMAC, settings and acks in the reply. Never raw CAN. No SMS. See "1NCE SIM" below.
- While the car is awake (CAN variant only): powers the CAN domain and listens on all four buses: CH1 EV/OBD, CH2 Thermal, CH3 Body, CH4 Inverter. It keeps per-session bus statistics and the 12V min/max. Optionally it logs raw frames to the SPI flash for signal discovery (off by default, never uploaded).

## Safety guarantees

**No CAN transmission, in layers:**
1. Hardware: the CH1-3 TX links are not fitted, and CH4 has none. The transceivers' TXD and S pins are pulled high (silent).
2. Silent pins (GPIO map rev C): `CANn_SCTL` (CH1-3) is not an nRF pin. It is each MCP2518FD's own INT0/GPIO0/XSTBY pin (pin 9), which drives S through Rn08 (1 k) against the Rn07 pull-up (10 k to 3V3_CAN; S high = transmitter off). After power-on, brown-out and every reset that pin is an input (IOCON PM0 = 1, TRIS0 = 1, XSTBYEN = 0, datasheet DS20006027A Register 3-2), so S is silent whenever a controller is unpowered, in reset or just reset. Straight after each reset, before any mode change, the driver drives it high as well, with single-byte IOCON writes in this order: byte 3 = 0x23 (SOF, GPIO mode), byte 1 = 0x01 (latch high while still an input), read back, byte 0 = 0x02 (output), read back. IOCON byte 2 is never written (errata DS80000789 item 5: that clears the latches, which would drive S low). The write guard refuses 32-bit IOCON writes, any byte-2 write, LAT0 = 0, PM0 = 0 and XSTBYEN = 1, so no code can drive S low. CH4's pin 9 is open (its S is tied to VIO) and gets the same sequence. Before any IOCON access the driver checks the OSC reply after RESET: OSCRDY set and every unimplemented OSC bit 0 (a missing or unsoldered controller, MISO reading all ones, then costs only its own channel, with no fault). Message-RAM reads are always whole words (datasheet 4.2).
3. Controller mode: `src/logic/ol_mcp2518fd.h` defines only the Configuration, Listen Only and Sleep modes. Normal, Normal 2.0, Restricted Operation and both Loopback modes have no constant at all. Compile-time asserts (`OL_STATIC_ASSERT`, `BUILD_ASSERT`) fix the run mode to Listen Only. They also require `SERR2LOM = 1`, so a system error drops to Listen Only and never to Restricted Operation. TXQ and TEF are off and FIFO 1 is a receive FIFO.
4. Write guard: every SPI register write goes through `ol_mcp_write_allowed()` / `ol_mcp_write8_allowed()`. It refuses TXREQ, TXQ, TEF, transmit-FIFO and message-RAM writes, any mode request outside the three above, and any IOCON write that could release the silent pin. Unit tests check all 8 mode values, the whole RAM range and all 256 values of each IOCON byte.
5. Read-back: after every mode request and every mode-change interrupt, the firmware reads the operating mode back. IOCON is read back after the silent pin is set up and at every 60 s CAN watch: GPIO mode, no XSTBY, output with the latch high and the pin reading high. An unexpected mode or IOCON value is a fault (a bad IOCON first puts the pin back to an input) once a second read shows it too: the whole CAN domain is switched off until the next wake, which starts it from scratch with a full power cycle. It stays off until reboot after three faults, or at once after a refused register write or a transmit window (owner-only dev TX build) that could not be proven closed.
6. Remote commands: no parser is compiled in. A command envelope in a reply (key 20) is skipped without being read, and event 15 is logged.

**Never wakes the car or keeps it awake:**
- The CAN domain is powered only from the car state machine's AWAKE state (pin 16 at or above the awake threshold). Never on a timer, never for an upload, never in PARKED or PROTECT. A randomised test of 200,000 steps checks this in C, and the Python mirror checks it again.
- CAN watch: while the domain is on, the 12V and the bus activity are checked every 60 s, whatever the owner's measure interval (these checks are not stored as readings). The domain switches off at the first reading below the awake threshold (the 2-reading rule only decides the AWAKE-to-PARKED event) and comes back after 2 stored readings in a row above it. So after the car sleeps the domain is off within about a minute, not after two owner measure intervals.
- Bus-silence cutoff: if the domain is on but no frame or bus error is seen for 5 min, it switches off until the next asleep-to-awake transition.
- Check-ins switch the domain off for their length (they hold the single work queue, so nothing could watch it or drain the controllers). If the car is still awake, a measurement right after the check-in powers it again.
- Back-powering rule (design 7.5) on power-down: controllers stopped, SPI suspended (sleep pinctrl disconnects SCK, MOSI and MISO), every CS, INT and FLASH_CS pin disconnected, and only then CAN_PWR_EN low. (Since map rev C the SCTL lines are inside the CAN domain and go down with it.) On power-up the order is reversed, with all chip selects high before the bus runs.

**No reconnect loops:**
- After a network failure there is one retry after 15 min, then the next slot. There is never more than one retry per slot, and check-ins are at least 60 s apart (except one immediate retry after 409 or 413).
- 401 (unknown device or bad MAC): one try per 24 h. 403 (revoked): one try per 7 days, kept across resets. 429 (rate limited): wait for the later of Retry-After (at most 24 h) and the next slot.
- HTTPS connection failures after registration (DNS, TCP, TLS, for example a server certificate the device does not trust): after 2 in a row, no 15 min retry, only the scheduled slots, until a check-in succeeds.
- 400 and 413 (P4.1): 413, or 400 on a frame above 1 KB, halves the frame size. A 400 on a frame of 1 KB or less starts a probe: a status-only frame, then the oldest records without hello. If only the hello is refused, it is not sent again until the next boot; if the oldest records alone are refused, they are freed without upload and logged as event 12 (v1 readings, v2 events + sessions). A server that refuses even the status gets status-only frames and nothing is dropped. So one field the server refuses cannot stop every upload.
- Self-protect: one last upload (plus its one retry), then nothing until the voltage recovers. "Last upload started" is stored before the radio goes on, so a brownout loop on a weak battery does not repeat it after every reset.
- If registration fails, or the network refuses PSM while the car sleeps, the radio goes to flight mode (CFUN=4, not CFUN=0, which writes the modem's flash every time) until the next check-in. It does not keep searching. While the car is awake (energy from its DC-DC) and the next check-in is within 2 h, a refused PSM keeps the PDN up instead (1NCE No-Harm-to-Network: no re-attach per upload); the first measurement after the car stops being awake switches it off, whether or not a check-in follows.
- No network (no registration within the search time): one retry after 15 min, then no retry, and each further failure doubles the routine slot, up to 24 h while the car sleeps and 1 h while it is awake. Alerts still try at once. The count starts over when the car wakes or any server answer arrives (1NCE No-Harm asks for an increasing back-off; three weeks in an underground garage at the default 4 h interval cost about 25 searches instead of about 250). The first search after boot may take up to 600 s (full US + EU band scan, LTE-M then NB-IoT), later ones 180 s.
- Registration lost outside a check-in (PSM granted, car parked in a dead spot): if it does not come back within 180 s, flight mode until the next check-in, so the modem's own background search does not run on the 12V battery.
- Crash-loop guard: after 3 boots in a row without a verified reply, the boot check-in (and a protect upload right at boot) is skipped and the normal schedule applies. It comes back once the last boot check-in started 24 h of uptime ago, so unplugging and replugging a device that has simply been offline still checks in at once.

**Data and battery:**
- The budget governor paces uploads to 3,000 kB a month: in data-saver mode the intervals are at least 60 min awake and 6 h asleep. When the budget is used up, only alert check-ins and one check-in a day remain. Without the modem's counter, every attempt that got past registration counts 6.5 kB, even when the connection then fails. Every ended PDP session counts 1 kB more (1NCE rounds each session up to whole kB). Bytes counted before the clock was ever known are capped at this month's pace when it becomes known. With the default budget the SIM's 500 MB lasts its whole 123 months even in the worst case (about 430 MB); see "1NCE SIM".
- PSM between uploads. The CPU only wakes for measurements and once a minute for the watchdog background feed.

**Integrity:**
- Frame counters are reserved in flash before use, so they are never reused. Downlink counters must strictly increase. MACs are compared in constant time. Every reply is verified before anything in it is applied.
- A reading is freed only when a verified reply acks it (or the 400 probe above skips it). Acks in a reply to a frame built while unclaimed are ignored: that frame carried control events only. A torn flash write (power lost mid-write) is detected and skipped.
- Claim: when a reply first says `claimed = true` and the clock is known, readings from more than 7 days before are freed instead of sent (the consent text says up to 7 days before pairing; the server drops older ones anyway).
- Hello text: the ICCID is sent as digits only (AT%XICCID pads a 19-digit ICCID with "F") and the modem firmware as printable ASCII. A segment never spans a gap of more than one day (the server refuses a larger step).
- Release: the ring buffer, events and summaries are erased. Settings return to firmware defaults, and the log flash is erased at the next CAN power-up. Counters continue. Event 16 reports the last erased reading.
- Watchdog: a task watchdog with a hardware WDT fallback. The main channel is 75 min (longer than the 60 min maximum measure interval) and the check-in channel is 15 min.

## 1NCE SIM

The device's SIM is 1NCE (owner decision: "when it comes to sims, design around 1nce"). Facts from help.1nce.com, the 1NCE Inc. and GmbH price lists (Oct 2026) and the Connect terms (01/2026), checked 2026-11-18.

| Topic | 1NCE | Firmware |
|---|---|---|
| APN / PDP context | Setting the APN is mandatory; automatic APN is not supported. Platform 2.0 SIMs (1NCE Inc. orders from 2026-10-01, 1NCE GmbH from Q4 2026): `sensor.net`. Platform 1.0 SIMs keep `iot.1nce.net`. No user name or password. IPv4 only ("IPv4 must be used") | `AT+CGDCONT=0,"IP","sensor.net"` while the radio is off, before the first attach (`modem.c`). Until an APN has registered on this device, a check-in without registration tries the other APN (`iot.1nce.net`) next; the one that registers is stored (NVS record 7) and used first, and is only given up after 4 failed registrations in a row (a replaced SIM), so ordinary coverage gaps never flip it. A wrong APN could never be fixed over the air, so both are built in. Kconfig `OL_APN`, `OL_APN_FALLBACK`, `OL_PDN_FAMILY` |
| Radio access | Coverage list (Oct 2026): US LTE-M and NB-IoT. No LTE-M in IT, PT, GR, SK, BG, HR, MT, CY (NB-IoT there); no NB-IoT in PL, LT, LU, RO, CY. 1NCE recommends LTE-M/NB-IoT as the primary RAT (2G/3G sunsets) | LTE-M preferred, NB-IoT only where no LTE-M cell is found (`OL_NBIOT_FALLBACK=y`). No band lock: the nRF9151's LTE-M and NB-IoT bands cover the US and EU. HTTPS over NB-IoT works but is slow (1NCE advises UDP there) and costs more energy per upload |
| PSM / eDRX | Set by each visited network; roaming SIMs may get the network's own timers (Telekom DE field report: TAU 1 h, active 60 s) or no PSM | PSM requested (TAU 24 h, active time 0 s). No eDRX request (no downlink is needed between check-ins). A refused PSM is handled as described under "No reconnect loops" |
| No-Harm-to-Network | Randomise, persistent PDN if the device sends again within 2 h, increasing back-off, no endless retries, no modem reboot on rejects, no keep-alives; suggested at most 24 attaches, 120 messages and 10 MB a month per device | PDN kept while the car is awake (attaches a day with PSM refused: typical 14 -> about 7, daily charging 44 -> about 5, aggressive settings 134 -> about 15). No-network back-off. No keep-alives, no modem reboots. Check-in times follow each device's own boot and car state, so a fleet does not synchronise |
| Quota | 500 MB + 250 SMS for 10 years, starting 3 months after 1NCE ships the SIM (usable in that grace period). Quota used up: SIM deactivated until a top-up (US $10 / EUR 10 per 500 MB); no top-up within 18 months, or 18 months without any traffic: Lifetime ends | Budget governor, default 3,000 kB a month (below). A powered device checks in at least once a day (at most every 24 h in the no-network back-off), so the 18-month inactivity rule only hits a device that is unpowered or in self-protect for 18 months, or a SIM that waits that long in stock |
| Data counting | Uplink + downlink incl. IP/TCP headers, handshakes, ACKs, retransmissions and DNS. Platform 2.0 rounds each PDP session to whole kB (examples round up) | `AT%XCONNSTAT` when available, else frame bytes + 6.5 kB per connection; plus 1 kB per ended PDP session |
| SMS | 250 for the SIM's life; MT-SMS only while on GSM; none on NB-IoT; a used-up SMS quota may deactivate the SIM (Connect terms 1.4) | None. No SMS code is built. The server must never send SMS to devices (no SMS wake-up) |
| NAT | Private static IPv4 behind NAT, connections opened by the device only; TCP idle 350 s, UDP idle 120 s; MTU should stay under about 1200 B; default DNS 8.8.8.8 | One TCP connection per check-in, closed at the end. Nothing is held open, no inbound traffic is needed |
| Breakout | Platform 2.0 SIMs break out in their 1NCE entity's region (1NCE Inc.: US) | No effect on HTTPS (Cloudflare anycast); EU devices on a 1NCE Inc. account see US breakout latency |

### Data budget

Per year, both directions, kB = 1000 B, against the share of 500 MB over 123 months (4,065 kB a month, 48.8 MB a year). Model and sources: `tests/test_data_budget.py` (run `python tests/test_data_budget.py --table`). Included: TLS handshakes (one full handshake a day when resumption works), DNS on every check-in (0.134 kB, Cloudflare's TTL is shorter than any interval), 3 % of check-ins with one failed attempt, and 1NCE's per-PDP-session rounding (+0.5 kB per session when PSM is refused). Per check-in: HTTPS resumed 2.93 kB, full handshake 6.83 kB (protocol 1.2 estimates plus DNS); 1NCE CoAP/DTLS 0.56 kB with DTLS Connection ID, 1.36 kB with a new DTLS-PSK handshake each time (without CID, the 120 s UDP NAT timeout breaks the session between uploads). All **UNVERIFIED** until test 8.

PSM granted:

| Schedule, check-ins a day | HTTPS, TLS resumed | HTTPS, full handshake every time | 1NCE CoAP/DTLS with CID | 1NCE CoAP/DTLS without CID |
|---|---|---|---|---|
| Default settings, typical use (2 h awake a day), 14 | 17.5 MB (36 %) | 36.0 MB (74 %) | 3.4 MB (7 %) | 7.2 MB (15 %) |
| Default settings, overnight AC charging every day (10 h awake), 44 | 51.9 MB (106 %) | 113.1 MB (232 %) | 10.0 MB (21 %) | 22.6 MB (46 %) |
| Most aggressive settings (5 min awake, 1 h asleep), 134 | 155.1 MB (318 %) | 344.5 MB (706 %) | 29.9 MB (61 %) | 68.8 MB (141 %) |
| Budget used up: 1 check-in a day + alerts, 2 | 3.7 MB (8 %) | 5.1 MB (11 %) | 0.7 MB (2 %) | 1.0 MB (2 %) |

PSM refused (flight mode between asleep check-ins, PDN kept while awake): typical 18.7 / 37.2 / 4.6 / 8.4 MB, overnight charging 52.7 / 113.9 / 10.8 / 23.4 MB, aggressive 157.8 / 347.3 / 32.6 / 71.5 MB a year, in the same column order.

The governor caps what any schedule can use: 3,000 kB a month = 36 MB a year (74 % of the share). Schedules above that run in data saver for part of each month (awake uploads every 60 min instead of 15). Worst case for the SIM: every one of the 123 months at the budget and then on the used-up floor (one check-in a day plus one alert a day, each counted as a full handshake with DNS and rounding) = 3,486 kB a month, about 430 MB in all, leaving about 70 MB for firmware updates. `tests/test_data_budget.py` fails if a change pushes this above 450 MB. Raising settings key 12 above about 4,000 kB a month only makes sense after buying top-ups for that device.

### Transport: numbers and recommendation (not changed here)

- The SIM's lifetime is safe with either transport, because the governor bounds it. The transport decides how often owners run in data saver.
- HTTPS with resumption (the contract's choice): typical use is 36-38 % of the share, so typical owners never see data saver; daily overnight charging is over the governor and runs in data saver part of each month.
- If TLS resumption does not survive PSM or flight mode on the nRF9151 (**UNVERIFIED**), every HTTPS check-in is a full handshake: typical use is 74-76 % of the share, about 3.0-3.1 MB a month, right at the governor, so typical owners would hit data saver in busier months. That is the protocol's own switch condition (1.4: "resumption does not survive PSM and typical use would exceed 3 MB a month").
- 1NCE CoAP/DTLS uses 2.4-5 times less data than resumed HTTPS (typical 3.4-8.4 MB a year), but 1NCE holds the PSK and sees the frames, the reply comes back as plain CoAP through the Device Controller (24 h expiry), the Cloud Integrator stops the fleet after 5 failed deliveries until restarted by hand, DTLS Connection ID support on `coap.os.1nce.com` is unknown, and 1NCE's docs disagree on whether 1NCE OS works with the US breakout that 1NCE Inc. SIMs are locked to (Dev Hub: Frankfurt, US East, Tokyo; Service Description Aug 2026: Frankfurt only).
- Recommendation: keep HTTPS as the primary transport and let test 8 decide, on a 1NCE SIM in the US (AT&T or T-Mobile LTE-M) and in the EU (Telekom DE): measure (1) bytes per resumed check-in including DNS (pass: at most 3.5 kB) and (2) whether the session resumes after PSM and after CFUN=4 (pass: yes). If (2) fails, switch to the 1NCE CoAP/DTLS path of protocol 1.4, after asking 1NCE about DTLS CID and 1NCE OS on the US breakout. Cheap savings that keep HTTPS: reuse the resolved address instead of a DNS lookup per check-in (about 5 %), and turn off Cloudflare NEL/Report-To headers for `/device/v1/*` (server side). Neither is applied here.

## Layout

```
CMakeLists.txt, Kconfig, prj.conf, VERSION    NCS application
factory.conf                                  factory image overlay (provisioning shell)
pm_ol.yml                                     flash partitions: 96 KB reading ring + 24 KB NVS
boards/nrf9151dk_nrf9151_ns.overlay           pin map (design 13.2, GPIO map rev C), SAADC, SPI2, WDT
certs/                                        root CA PEM files (see certs/README.md)
src/logic/      plain C99, no Zephyr headers, unit tested on a PC:
  ol_settings   settings document: defaults, limits, clamp/apply, offset trim
  ol_carsm      car-awake state machine, resting, self-protect, CAN power decision, overvoltage guard
  ol_alerts     low warning/critical, fast drop (24 h bucketed window), hysteresis, upload rate limit
  ol_sched      upload scheduling, retries/backoff, 401/403/429 handling, data budget governor
  ol_batch      segments and exact byte budgeting of frames
  ol_cbor       strict CBOR subset (writer and reader)
  ol_proto      frames, uplink body, downlink parse + MAC check
  ol_ring       12V reading ring on flash (torn-write safe)
  ol_can_summary CAN session accumulators
  ol_disclog    discovery log layout on the SPI NOR
  ol_mcp2518fd  MCP2518FD registers, listen-only write guard (incl. IOCON), bit timing, filters, RX objects
  ol_mcp_drv    MCP2518FD listen-only driver on an abstract SPI bus: reset, silent pin, start, service, stop
  ol_adc        code -> pin-16 mV, two-point calibration
  ol_http       HTTP/1.1 request head and response parser
  ol_time       calendar (budget months), AT+CCLK parsing
src/            Zephyr / NCS glue: main (work queue), measure (SAADC + MEAS_EN), can_domain,
                mcp2518fd_lom (SPI bus for ol_mcp_drv), nor_flash, modem (LTE-M/NB-IoT, PSM, 1NCE APN), transport
                (HTTPS), store (NVS + ring partition), crypto (PSA key), factory_shell (factory image only)
tests/          C unit tests, C trace driver, Python mirror of the state machine, 1NCE data budget model
```

## Building with the nRF Connect SDK (later)

Builds with NCS v3.3.5 (first clean build 2026-11-20; see FLASHING.md for the exact command, programmer wiring and flashing). From this folder, in an NCS environment (`nrfutil sdk-manager` / toolchain shell):

```
west build -b nrf9151dk/nrf9151/ns -p
west flash
```

- Root CAs: put the PEM files in `certs/` first; the build stops without them.
- Build ID: add `-- -DCONFIG_OL_FW_BUILD_ID=0x<first 8 hex digits of the commit>`.
- Discovery log (owner's own car only): `-- -DCONFIG_OL_DISCOVERY_LOG=y`.
- 12V-only board: `-- -DCONFIG_OL_VARIANT_CAN=n`.
- Factory image (provisioning shell over RTT): `-- -DEXTRA_CONF_FILE=factory.conf`. Shell commands: `ol provision <id> <key> [gain_ppm offset_uv cal_unix [hw_rev]]`, `ol clear` (removes bench readings, keeps counters), `ol status`. The key goes straight into PSA storage without the export flag. Then flash the production image and enable APPROTECT (protocol 2.1). The key, device ID and calibration must survive that second flash: both images need the same partition layout (generate one `pm_static.yml` from the first NCS build and use it for both; `pm_ol.yml` alone is dynamic placement, and the shell changes the image size), the production image must be programmed with sector erase only (a full chip erase removes them), and the station should see a 200 from a bench check-in (device still unclaimed) before APPROTECT closes RTT. Do that bench check-in with the 1NCE SIM that ships in the device: the APN that registers is stored (NVS record 7) and kept, and it also starts the SIM's traffic history (1NCE ends a SIM's Lifetime after 18 months without traffic, so do not keep provisioned SIMs in stock that long). The factory image keeps no shell history (`CONFIG_SHELL_HISTORY=n`), since the key is typed as an argument. **Not done yet:** `pm_static.yml` needs a real build to generate.
- Logs: SEGGER RTT over the SWD pads (no UART is routed to a connector on this board).
- For the custom board, copy the nRF9151 DK board files into `boards/` under a new name and keep the overlay; the pin map is the same.

## Tests

The host tests need any C99 compiler (gcc, clang or MSVC `cl`) and Python 3:

```
python tests/run_tests.py            # builds tests/build/, runs the C tests, then the Python mirror
python tests/test_state_machine.py   # Python only (skips the C cross-check if sm_trace is not built)
python tests/test_data_budget.py --table   # the 1NCE data budget tables
```

- `tests/test_*.c` (81,736 checks): settings clamping, the state machine (including a 200,000-step random run with CAN watch ticks and check-in pauses, checking that CAN is on only while AWAKE and never after a reading below the awake threshold), alerts and hysteresis, the scheduler (retries, blocks, protect, budget, uptime wrap, state kept across resets, Retry-After cap, HTTPS failures, the no-network back-off and when the PDN is kept), the 400/413 probe, CBOR strictness, the protocol test vectors byte for byte (P3.9 uplink body, MAC and frame; downlink parse and MAC), the reference frame sizes (148, 108 and 151 B; session 73 B), random batches (exact size, within budget, lossless round trip, no step above one day), a body built by the firmware's encoder pinned byte for byte (`test_fwvector.c`; the server's vitest parses the same bytes), the flash ring (reboot, torn write, overflow, wipe, number floor), the discovery log, MCP2518FD write guard and bit timing, ADC calibration, HTTP parsing and CAN summaries. `test_mcp.c` runs the whole MCP2518FD driver against a fake controller that commits SPI writes byte by byte, clears the IOCON latches on a byte-2 write (the erratum) and models pin 9 and S: the IOCON addresses, values and order (after RESET and the oscillator, before any CiCON write and the Listen Only request), with the latch powered up low or high, CH4's open pin, a bus error at every transaction of a start, lost IOCON writes, pin 9 shorted low, a stuck or forbidden mode, a brown-out reset while listening, stop and restart, and the receive path. S is never driven low in any of them.
- `tests/test_state_machine.py`: a line-by-line Python mirror of `ol_carsm`, `ol_alerts` and `ol_sched`, with scenario tests, invariant checks over 40 random 15-day runs with CAN watch ticks, check-in pauses and resets (CAN only when AWAKE and off after any low reading, at most one retry per slot, 60 s spacing, nothing in self-protect after the last upload even across resets, one alert upload per type per 6 h), a brownout loop in self-protect, a crash loop on a dead network, CAN-off timing after the car sleeps with a 15 min measure interval, an always-failing network run and 15 days without any registration. If `tests/build/sm_trace` exists, it runs the C code on the same random scenarios (some with no network at all) and requires identical output at every step.
- `tests/test_data_budget.py`: the 1NCE data model (see "1NCE SIM"). Fails if the default monthly budget plus the used-up floor could exceed 450 MB over the SIM's 123 months, if typical use with TLS resumption no longer fits under the governor, or if a schedule needs more than 1NCE's suggested 24 attaches a day with PSM refused. Reads the default budget from `ol_settings.c`.

## Deviations from the contract and design (with reasons)

| What | Why |
|---|---|
| Overvoltage guard triggers at 21.0 V, not 28 V | With gain 1/4 and the 0.6 V reference the SAADC saturates at 21.6 V on pin 16, so 28 V can never be read. Near saturation is treated as "possibly above 28 V" and the next measurement is skipped (flag 4). |
| `hello` reset reason = Zephyr `hwinfo` RESET_* bits, not raw RESETREAS | `hwinfo` is the supported non-secure path on the nRF9151. The server should treat the field as opaque until this is settled. A power-on reset after the first boot is logged as event 4 (brownout), because RESETREAS has no brownout bit. |
| Frames before the last one in a check-in omit `Connection: close` | The contract lists `Connection: close` and also allows up to 4 frames per connection. Keep-alive on the earlier frames lets the 4 frames share one TLS connection. The last frame carries `Connection: close`. |
| Unclaimed devices also send control events (7 settings applied, 13 trim, 16 wiped) | The contract says "status-only frames", but the server must see event 16 to clear `wipe_pending` (P4.2 step 9). Other events and readings wait for the claim. |
| Event time 0 when the clock was never set in that boot | Events have no "clock not set" flag (readings do). |
| `status.mode` bit 5 (full TLS handshake) is always 0 | Reading the modem's handshake status is not wired up (its socket option was not confirmed). |
| Data use: AT%XCONNSTAT if the modem has it, else frame bytes + 6.5 kB per connection; plus 1 kB per ended PDP session | 6.5 kB is the full-handshake figure (P1.2), so the governor saves data rather than overspends while the real figure is unknown. 1NCE rounds each PDP session up to whole kB, which the modem's counter does not see. kB = 1000 bytes. |
| Extra safety rules not in the design | CAN bus-silence cutoff (5 min). CAN watch every 60 s and CAN off at the first low reading. CAN off during check-ins. 60 s minimum between check-ins. Crash-loop guard (3 unconfirmed boots, reset after 24 h of uptime). No 15 min retry after 2 failed HTTPS connections in a row. Retry-After capped at 24 h. After a fast-drop alert clears by recovery, its comparison window restarts so it cannot flap. |
| 400 handling | P4.1 says "drop that frame's batch from the retry". Here a batch is only dropped after a status-only frame went through and the same oldest records were refused again at the smallest size; it is logged as event 12 (`ring_overflow`, v1 readings, v2 events + sessions), the closest existing event. A refused hello is dropped for the rest of the boot (no event exists for that; RTT log only). |
| Modem off between check-ins = CFUN=4 | Design 5.4 said CFUN=0. Nordic warns that CFUN=0 writes the modem's NVM each time and recommends CFUN=4 for frequent switching; power is the same. |
| PSM refused while the car is awake: radio stays registered | Design 5.4 switches the radio off after every check-in without PSM. 1NCE's No-Harm-to-Network guideline asks for a kept PDN when the device sends again within 2 h and suggests at most 24 attaches a day; at the 15 min (or 5 min) awake interval that rule was broken (44-134 attaches a day). The car's DC-DC carries the idle current; the first measurement after the car stops being awake switches the radio off. While the car sleeps nothing changed. |
| NB-IoT fallback (LTE-M preferred) | The firmware was LTE-M only (protocol 1.2 sizes and energy assume LTE-M). 1NCE has no LTE-M in eight EU countries that have NB-IoT. Bytes per upload are about the same; energy per upload is higher on NB-IoT (**UNVERIFIED**). `OL_NBIOT_FALLBACK=n` restores LTE-M only. |
| No-network back-off, lost-registration flight mode, 600 s first search | Not in the design. 1NCE No-Harm (increasing back-off, no endless retries) and the 12V rule: a car parked out of coverage must not cost a search every slot, and the modem must not search in the background. The first search after boot gets 600 s for a full band scan. |
| APN set by the firmware, with a fallback | The design and contract named no APN. 1NCE requires one (no automatic APN) and has two in use (`sensor.net` on Platform 2.0, `iot.1nce.net` on 1.0). |
| Settings details | A missing key takes the firmware default and is not marked as clamped. A trim reference of the wrong shape is dropped and reported as clamped (bit 13). An upload interval between two allowed values goes to the nearest one, and a tie goes to the longer one. A document whose version is not above the applied one is ignored. |
| Calibration formula | The contract names the fields only. Here: `Vcal = Vin x (1 + gain_ppm / 1e6) + offset_uv` (`ol_cal_from_points` computes them from the 11.000 / 14.000 V readings). The factory tool and server must use the same formula. |
| Sessions | `kind` is always 3 (awake) and the only metrics are 13/14 (12V min/max), because no CAN signals are decoded yet (contract: provisional). `kbps` is estimated bits on the wire per second, not bus load. |
| Filters | Hardware filter 0 accepts all frames (needed for bus statistics and discovery). Decoded IDs go in `filters[]` in `can_domain.c` later. |
| Bit rates | 500 kbit/s nominal and 2 Mbit/s data per channel (Kconfig), until the listen-only capture (test 3) measures them. Listen Only never disturbs a bus whose bit rate is wrong. |

## Not verified

- **Nothing has been built with NCS.** Unchecked API details include `lte_lc_psm_param_set_seconds`, the LTE event fields, `TLS_CIPHERSUITE_LIST` on the modem, the task watchdog's HW fallback settings, PSA persistent keys in the chosen TF-M profile and the `CONFIG_TFM_*` symbols. Unchecked devicetree details: the `wdt0` label, SPI2 with I2C2/UART2 disabled, `NRF_SAADC_AIN6` and the sleep pinctrl `low-power-enable`. The `pm_ol.yml` placement syntax is unchecked too. Expect a round of build fixes.
- MCP2518FD: that FIFOUA is relative to RAM start (as Microchip's driver uses it), that EFMSGCNT counts in Listen Only, and the IOCON SOF write right after reset.
- MCP2518FD IOCON (silent pin): that the GPIO0 status bit reads the pin while it is an output (the read-back and the 60 s check rely on it; if it does not, every start faults and CAN stays off, which is safe but needs a fix), and the erratum's scope. Errata DS80000789 item 5 says writing IOCON bytes 2 and 3 in one SPI write clears LAT0/LAT1; Linux mcp251xfd developers (2024 GPIO patch series) report that any write to byte 2 does, and their workaround writes byte 3 on its own. The firmware follows the stricter reading (byte 2 never written, byte 3 written while GPIO0 is still an input) and verifies the latch before making the pin an output. Bench check: scope S on CH1-3 through power-up, start, stop and power-down; it must never go low.
- CA-IF1051VS receiver behaviour in silent mode (bench test 3).
- Modem: PSM granted on 1NCE's networks, TLS session resumption across PSM, `AT%XCONNSTAT` on the nRF9151, the `AT+CCLK` default value, whether all the root CAs fit (protocol section 10).
- 1NCE APN and PDP context: that `AT+CGDCONT=0,"IP","sensor.net"` is accepted in CFUN=0 and CFUN=4 and survives CFUN=4 -> 1 (modem firmware for the nRF9151); that a wrong APN shows up as a failed registration within the search time (if a network attaches without a PDN instead, the device sees DNS failures, `OL_NET_CONN_FAIL`, and the APN fallback does not trigger; add an `AT+CGPADDR=0` check then); whether a new Platform 2.0 SIM also accepts `iot.1nce.net`; whether an `IPV4V6` request is accepted (the firmware asks for `IP`). The factory bench check-in must see a 200 with the SIM batch that ships.
- 1NCE networks: which operator and bands carry 1NCE LTE-M and NB-IoT per country; whether NB-IoT registers at all with a 1NCE SIM (a 2025 DevZone report from Germany: LTE-M yes, NB-IoT never); PSM and eDRX timers granted on AT&T, T-Mobile US and the EU LTE-M networks; the link MTU (`AT+CGCONTRDP=0`; 1NCE asks for under about 1200 B) with Cloudflare's full certificate chain; whether AT&T or T-Mobile want extra device approval for an nRF9151 product on a roaming (MCC/MNC 901-40) SIM.
- Lost registration: that the modem reports `+CEREG` 2 or 4 when the cell is gone while PSM is granted (at the TAU or at the next uplink), so the 180 s flight-mode timer starts; that `k_work_schedule_for_queue` from the LTE handler is fine in NCS 2.9.
- NB-IoT: HTTPS and TLS timing (1NCE quotes 1-10 s latency; the socket timeouts are 30 s per operation and 60 s per exchange), and energy per upload.
- Sleep current with this firmware (design test 1c), energy and bytes per upload (test 8).
- The 12V calibration accuracy (test 1a/1b) and the awake threshold on the real car (test 3).
