# Nova Light dev TX build: sending CAN frames from your own test board

The dev TX build is a special firmware for **one** Nova Light: your own test board, in your own car, on
the spare ICC. It lets you send CAN frames on three of the car's networks from /admin, over LTE: lock and
unlock first, then whatever the captures show. Nobody else gets it. Never put it on a customer's board,
and never publish it as a normal release.

The normal and customer Light firmware does not change. It stays listen-only: with the build switch
off, none of the transmit code below is compiled.

| Piece | Where |
| --- | --- |
| Signed command format, checks, send plan | `fw/lib/lighttx` (tests in `fw/tests/lighttx`) |
| Commands, presets, live session on the board | `fw/nrf/src_light/lighttx.c`, `main_light.c` |
| Transmit window on the CAN controllers | `light/firmware/src/logic/ol_mcp_drv.c`, `ol_mcp2518fd.c`, `light/firmware/src/can_domain.c` (tests in `light/firmware/tests/test_mcp.c`) |
| Check-in fields | `fw/lib/lightci` |
| Build switch | `fw/nrf/light_tx.conf`, plus your own `fw/nrf/light_tx_key.conf` (never committed) |
| Server, /admin Transmit panel, dev release channel | Fisker-Ocean-Apps, `hardware` |

## What keeps it safe enough

Restrictions are kept to a minimum on purpose: there is no list of allowed message IDs. These are what
remain:

* **No diagnostic requests.** The firmware refuses the identifiers used for diagnosis (11-bit 0x700 and up,
  29-bit 0x18DAxxxx and 0x18DBxxxx) with result 2: they reach control units on every network through the
  gateway, also those that are not wired to the box.

* **Only your key.** Every command is signed in your browser with your **dev command key**. Its public
  key is built into the firmware. The server only stores and passes commands on. It cannot make a
  command or change one, and neither can anyone who gets into the server.
* **Each command works once, and not for long.** Every command carries a counter. The board saves the
  counter before it acts and refuses any counter that is not higher. A command also expires: by
  default 5 minutes after you make it, and never more than an hour after.
* **Channels 1-3 only.** Channel 4 has no TX link on the board, and the firmware refuses it as well.
  The channels stay silent and listen-only. A channel leaves that state only while it sends one
  command (in Normal CAN FD mode, which sends classic frames too, so it never disturbs other units' CAN FD
  frames), then goes back. If the firmware can't prove the channel is silent and listening again, it
  switches the whole CAN side off until the board restarts.
* **It stops on errors.** A command stops, and the channel goes back to listen-only, on bus-off, on a
  transmit error count of 96 or more (error warning), or on a frame that isn't sent within 50 ms
  (for example because nobody acknowledged it). The result says which.
* **Limits per command.** At most 200 frames in total, and at most 10 seconds of planned gaps between
  them. A command over either limit is refused whole, never cut short. The board also stops any
  command after 10 seconds.
* **Only while the car is awake.** Frames are sent only while the car is awake and the board's CAN
  side is already on. A command never switches the CAN side on.
* **The harness only reaches these networks:** I-CAN1, I-CAN2 and Body CAN. Chassis, brake, ADAS and
  inverter networks are not wired to the box.

## 1. The board

Use one test board only.

1. **Fit the TX links.** Fit 0 ohm resistors at **R105** (CH1), **R205** (CH2) and **R305** (CH3).
   Channel 4 has no TX link and stays listen-only.
2. **Wire the harness** (car side, 500 kbit/s each):

   | Box channel | Car network | Where |
   | --- | --- | --- |
   | CH1 | I-CAN1 (infotainment) | ICC connector **A9 (CAN-H) / A16 (CAN-L)** |
   | CH2 | I-CAN2 (private gateway-to-ICC network) | ICC connector **A17 / A24** |
   | CH3 | Body CAN (BCM; the door locks are on the BCM) | wherever you tap it |
   | CH4 | listen-only, never transmits | as before |

   Check every pin against the car before you plug in. The car's networks are already terminated at
   their ends, so make sure the box adds no 120 ohm termination of its own. (Whether the Light board
   fits any termination has not been checked: see section 9.)
3. **Bit rates.** All three are 500 kbit/s, which is the build's default (`CONFIG_OL_CAN1..3_BITRATE`).
   The CAN FD data rate (default 2 Mbit/s) matters only for frames you send as FD. The Kconfig help
   text still names the channels "EV / OBD", "Thermal" and "Body". Those labels are left over from the
   original harness and don't matter here.

## 2. Make your dev command key

hardware.oceanlive.org/admin, the board's **Transmit** panel, **Make a dev key**. The page makes a new
key in the browser. It downloads `light-tx-dev-key.json`, the private key (its 32-byte seed with the
public key), and shows the **public key** as 64 hex characters.

* Keep `light-tx-dev-key.json` somewhere safe and private, like the release signing key. Anyone who has
  it can send frames from your test board. Never put it in a repository: `.gitignore` already ignores
  the name, but don't rely on that.
* The public key hex goes in two places: into the firmware (section 3), and into /admin when you mark
  the board (section 5).
* If you lose the private key, make a new one and build and flash again by cable. The board accepts
  only the key it was built with.

## 3. Build it

On the Windows PC, set up as in [light-bringup.md](light-bringup.md) (sections 0 to 2).

Make a local file `C:\nova\fw\nrf\light_tx_key.conf` with your public key. Git ignores this file;
never commit it:

```
CONFIG_OL_LIGHT_TX_PUBKEY="<your 64 hex characters>"
```

Build the research build with the TX switch and your key file, listed last. The research build is
recommended because it keeps its own large data count, so live sessions don't slow down the normal
check-ins (section 7):

```powershell
cd C:\ncs\v3.3.5
west build -p always -b nrf9151dk/nrf9151/ns -d C:\nova-build\light-tx C:\nova\fw\nrf -- `
  '-DFILE_SUFFIX=light' '-DPM_STATIC_YML_FILE=pm_static_light.yml' `
  '-DEXTRA_CONF_FILE=light_research.conf;light_tx.conf;light_tx_key.conf'
```

Without research: `'-DEXTRA_CONF_FILE=light_tx.conf;light_tx_key.conf'`. Instead of the key file you
can also put the key on the command line: `'-DCONFIG_OL_LIGHT_TX_PUBKEY=\"<hex>\"'`.

The build stops with `OL_LIGHT_TX needs OL_LIGHT_TX_PUBKEY (64 hex chars)` if the key is missing or
wrong.

**Version numbers.** The board installs an update only if its version is higher than the one running.
Give every dev build a higher version in `C:\nova\fw\nrf\VERSION` than the last one, for example by
raising `PATCHLEVEL`. Sign it with that same version:

```powershell
novaboot sign --key C:\nova-keys\owner.key --target nrf --version 0.1.7 C:\nova-build\light-tx\merged.hex C:\nova-build\light-tx-0.1.7.nova
```

## 4. Flash it once by cable

Flash it over the firmware that is on the board. The bootloader, the 12 V calibration and the pairing
are kept:

```powershell
probe-rs download --chip nRF9151_xxAA --binary-format bin --base-address 0x10000 C:\nova-build\light-tx-0.1.7.nova
probe-rs reset --chip nRF9151_xxAA
```

To watch it: `probe-rs attach --chip nRF9151_xxAA C:\nova-build\light-tx\nrf\zephyr\zephyr.elf`. At
start it logs `DEV TX BUILD: signed transmit on CAN channels 1-3 (owner test board only)` and the last
counter it used. If it logs `no valid OL_LIGHT_TX_PUBKEY`, it refuses every command.

This is the only time you need the cable. After this, dev builds come over LTE (section 6).

## 5. Mark the board "dev TX" in /admin

On the board's **Transmit** panel, switch **dev TX** on and paste the same public key hex. The server
uses the key to check each command before it queues it. The board checks the signature again itself.

Only a board marked dev TX is sent commands and live sessions, and it gets only the dev release
channel. Switch dev TX off to stop all three.

## 6. Dev releases over LTE

/admin, **Releases**, upload the signed `.nova` with target **Nova Light** (`nrf-light`) and channel
**dev (dev-TX boxes only)**.

* A dev release is offered **only** to boxes marked dev TX. No other box ever sees it, and it does not
  appear in the public update list.
* A board marked dev TX is offered **only** dev releases. A normal Light release never replaces your dev
  build.
* The board downloads and installs a dev release exactly as it does a normal update: only while the car
  is awake, then it installs at the next parked reading with at least 12.2 V. The release needs a
  higher version than the one running (section 3).
* **Going back to normal.** Switch dev TX off. The board then gets normal releases again, but only ones
  with a **higher** version than the dev build it runs. If your dev versions are ahead of the normal
  ones, flash the normal firmware by cable instead.

## 7. Using the Transmit panel

1. **Load key**: pick `light-tx-dev-key.json`. The page keeps it in memory only and never uploads
   it. It refuses a file whose public key doesn't match its seed. Reloading the page forgets it.
2. **Start live session** (30 minutes by default; at most 60). The board learns about it at its next
   normal check-in. From then until the session ends it checks in every 10 seconds, so a command arrives within about 10 seconds and its result about 10
   seconds later. **Stop live session** ends it. Without a session, a command waits for the board's
   next normal check-in: every 5 minutes while the car is awake with the research build, and much
   less often while it sleeps.
3. Send something:
   * **Lock / Unlock** runs the preset stored on the board. Until you have stored one, the result is
     code 11, "preset empty".
   * **Raw frame**: channel 1-3, ID (11-bit, or 29-bit with "extended"), CAN or CAN FD (with or
     without bit-rate switch), 0-8 data bytes (CAN FD: 0-8, 12, 16, 20, 24, 32, 48 or 64), how many
     times, and the gap in ms between repeats. Up to 8 frames in one command. They go out in order:
     each frame its number of times, then the next one.
   * **Set preset** stores frames on the board as the lock or unlock preset. Nothing is sent. Use the
     raw frame form to try a frame first, then store exactly that.
4. **History** shows each command and its result once the board reports it:

   | Code | Meaning |
   | --- | --- |
   | 0 | done |
   | 1 | bad signature (wrong key, or the board was built with another key) |
   | 2 | bad format, or a diagnostic identifier |
   | 3 | counter already used |
   | 4 | expired, or the board's clock isn't set yet |
   | 5 | made for another board |
   | 6 | car asleep, or CAN side off |
   | 7 | over the limits (200 frames, 10 s) |
   | 8 | bus-off: stopped |
   | 9 | transmit errors too high (TEC 96 or more): stopped |
   | 10 | frame not sent within 50 ms (no acknowledgement?), or the 10 s limit: stopped |
   | 11 | preset empty |
   | 12 | channel refused (only 1-3) |
   | 13 | CAN fault: the CAN side is off until the board restarts |
   | 255 | cancelled in /admin before the board got it |

   **Sent** is the number of frames that really went out. **TEC/REC** are the highest transmit and
   receive error counts seen during the command. **Flags**: 1 bus-off, 2 error-passive seen, 4 stopped
   early, 8 preset stored.

The server sends one command per check-in, lowest counter first, and sends it again until a result
comes back or it expires. The board never runs the same counter twice.

### Data

A live session costs about 6-7 KB per check-in, so about 1.2 MB for 30 minutes. The bytes are counted
twice: in the board's monthly data count, and in a separate live-session total shown as "live kB" in
/admin. During a session the board does not slow down for its monthly budget.

With the research build, the monthly count is the research build's own one (20 MB), so sessions don't
affect anything else. Without research, sessions use up the normal 3 MB month quickly. When the month
is used up, the board slows its normal check-ins until the month ends. It still downloads dev releases
(the dev TX build ignores the monthly budget for updates, so a fix can always reach it over LTE), but
it may take longer to notice them and to start a new live session.
The SIM's real limit is 500 MB for its whole life: watch the balance in the 1NCE portal.

## 8. Capture first, then send

Don't guess frames. Find the real one first:

1. With the research build (the same board, built with `light_research.conf`), capture while you lock
   and unlock with the key or the app. Read the capture with `fw/tools/lightres.py`
   ([light-research.md](light-research.md), sections 4 to 6). Find the ID that changes exactly then, on
   which channel, and its bytes.
2. Look for a rolling counter or checksum in the frame (a byte that counts up, or one that changes
   with every other change). If there is one, a copied frame may be ignored, or may set a fault code.
   You would then have to work out how to compute it.
3. Send it once as a raw frame with the car awake and parked: repeat 1, on the channel where you saw
   it. Then try the number of repeats and the gap the car itself uses.
4. When it works, store it with **Set preset** as lock or unlock. From then on the buttons run it.

Background: [nova-design.md](nova-design.md) lists the ICC lock-request message on I-CAN1 as the candidate
for the ICC's central-lock request, still unconfirmed. The BCM drives the locks,
on Body CAN. A frame sent on I-CAN1 has to pass the gateway to reach
the BCM, and the gateway may not forward it. That is the reason CH3 (Body CAN) is wired too.

## 9. Limits and what has not been checked

* **Nothing here has run on a real board or in the car yet.** The command checks, the send plan, the
  check-in fields and the transmit window are tested on the PC only: `fw/tests/lighttx`
  (`python3 fw/tests/lighttx/run_host.py`, and in CI with twister) and `light/firmware/tests`
  (`python3 light/firmware/tests/run_tests.py`, which now also runs every test with the TX switch on).
  The Nordic build of the dev TX firmware was not compiled where it was written. CI builds it once
  with a public test key.
* [ ] Bring-up on the bench before the car: a CAN adapter on CH1 at 500 kbit/s, a raw frame sent and
      seen, then bus-off on purpose (no other node, or a shorted bus) to check that the board stops and
      reports code 8 or 10.
* [ ] That LAT0 = 0 really pulls the transceiver's S pin low through Rn08 against the 10 k pull-up
      Rn07, and that 10 microseconds is long enough before the first frame.
* [ ] The MCP2518FD details the driver relies on: changing to Configuration mode aborts a pending
      frame; TXQ status bits (empty, attempts used up) behave as the datasheet says; three
      retransmission attempts (TXAT = 01).
* [ ] Whether the Light board fits a 120 ohm termination on CH1-3.
* [ ] The harness pins on the real car (section 1).
* [ ] The live session end to end: the check-in every 10 s on an attached PDN, the real data per
      check-in (the 6-7 KB above is an estimate), and that the server answers a check-in every
      10 seconds from a dev-TX board without limiting it.
* [ ] The dev release channel: a dev release reaching only the dev-TX board, and a normal release not
      replacing it. The /admin names used here (Transmit, Make a dev key, dev TX, dev
      (dev-TX boxes only)) come from the plan for the panel. Check them against the page.
* [ ] Any lock or unlock frame at all (section 8).
