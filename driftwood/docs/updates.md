# Firmware updates and developer access

Status (Nov 2026): **bootloaders for the supervisor and the video card, signed images, developer
certificates with leases and remote revocation, usage check-ins (server + /admin + Nova app) and the
update tool are done and tested** (fw/lib/novaboot 17 tests, server 4, app 4, plus tool-made images, certificates and tokens
checked by the C code). Not yet run on a real board.
Self-updates over the internet (server, /admin Releases, the Nova app's updater for both chips, the app
and Android) are done and tested too. The nRF9151 (SuperNova) has the bootloader and the new Nova firmware too.

## The idea

* Every firmware image is **signed**. The bootloader checks the signature at every start and refuses
  anything else, so a box only runs firmware you released.
* The **bootloader itself is locked**: it is never changed over the air (a broken bootloader could not
  be repaired remotely). It is written once, at the factory, with the ST-Link.
* To let **certain people run their own firmware**, you give them a **developer certificate**: you
  sign their public key together with **one box's unique chip ID**. That box then also accepts images
  they sign. Nobody else's box does, and the certificate can't be moved to another box.
* **Locking a box again** (`lock`) removes the certificate; it runs only your firmware from then on. It does not
  revoke the certificate: whoever still has it can install it again. To take access back for good, revoke it.
* **Leases and remote revocation:** a certificate can carry a lease (say 20 starts of the developer's
  firmware). The box then needs a renewal from your server to keep going; the server only renews
  active certificates. **Revoking** one in /admin makes the server send a signed revocation instead:
  the bootloader deletes the certificate and refuses that serial for good.
* **Usage data:** boxes with a developer certificate check in with hardware.oceanlive.org, and /admin
  shows per certificate when it was last seen, check-ins, which firmware runs (theirs or yours, version,
  how many different builds), developer starts and the lease. Ordinary boxes never check in.

## Keys

| Key | Who has it | Used for |
| --- | --- | --- |
| `owner.key` (secret) | You only, offline (password manager or a USB stick, never the repository) | Signing releases and certificates |
| `owner.pub` | Built into the bootloader | Checking them |
| `<dev>.key` (secret) | The developer | Signing their own builds |
| `<dev>.pub` | Sent to you | Goes into their certificate |
| `lease.key` (secret) | The update server (Cloudflare secret `LEASE_KEY`) | Signing lease renewals and revocations only: it can't sign firmware or certificates, so a server breach can't install anything |
| `lease.pub` | Built into the bootloader | Checking them |

No secret key is in the repository. For development, make a throwaway pair with `novaboot.py keygen fw/boot/keys/dev-owner`
and `dev-lease` (fw/boot/keys/README); the bootloader build uses them by default, and CI makes a fresh pair on every run.
Production bootloaders are built with your real `owner.pub`. `.gitignore` refuses every `*.key` file.

**If `owner.key` is lost,** boxes can't be updated any more except with the ST-Link. **If it leaks,**
anyone can sign firmware for every box. Keep two offline copies.

## Everyday use (`fw/tools/novaboot.py`, needs `pip install pymonocypher`)

```sh
# once
novaboot.py keygen owner                             # owner.key (secret) + owner.pub
novaboot.py keygen lease                             # lease.key (secret, goes to the server) + lease.pub
west build -b nova_core Driftwood/driftwood/fw/boot -- -DNOVA_OWNER_PUB=owner.pub -DNOVA_LEASE_PUB=lease.pub
# server (Fisker-Ocean-Apps/hardware): put owner.pub's hex in wrangler.jsonc OWNER_PUB, then
wrangler secret put LEASE_KEY                        # paste the contents of lease.key

# a release
west build -b nova_core Driftwood/driftwood/fw/app/supervisor
novaboot.py sign --key owner.key --target supervisor --version 0.2.0 build/zephyr/zephyr.bin supervisor-0.2.0.nova
novaboot.py flash /dev/ttyNova supervisor-0.2.0.nova  # from the compute module, or a PC on that UART

# giving Alex access to one box
novaboot.py info /dev/ttyNova                         # shows that box's device UID
novaboot.py cert --key owner.key --uid <UID> --dev-pub alex.pub --serial 7 --holder "Alex" --lease 20 alex-box.cert
#   (for the video card: novaboot.py --card info shows its UID; cert ... --targets card)
#   -> paste the hex it prints into hardware.oceanlive.org/admin, "Register a developer certificate"
novaboot.py unlock /dev/ttyNova alex-box.cert         # Alex can now: sign --key alex.key --dev-serial 7 ...
#   the box checks in, gets its first lease renewal, and starts Alex's builds

# taking it back
#   remotely:   /admin -> Revoke. Reaches the box at its next check-in (see "Limits" below)
#   on the box: novaboot.py lock /dev/ttyNova        # only removes it: Alex can install it again
#   offline:    novaboot.py token --key owner.key --revoke --serial 7 --uid <UID> r.tok
#               novaboot.py deliver /dev/ttyNova r.tok    # refuses certificate 7 on this box for good
```

`--card` in front of `info`, `flash`, `unlock`, `lock` or `deliver` talks to the video card's bootloader, `--nrf` to
SuperNova's nRF9151 on its own UART (SMARC SER2).

Stop the Nova app first when using the tool on the compute module: only one program can own the UART.

## At the factory (ST-Link, once per box)

```sh
openocd -f fw/boards/oceanlive/nova_core/support/openocd.cfg \
  -c "program build/boot/zephyr/zephyr.hex verify" \
  -c "program supervisor-0.2.0.nova 0x0800B000 verify reset exit"
```

The video card the same way, with its own ST-Link header: `west build -b nova_card .../fw/boot` and a
card image signed with `--target card`.

After that, every update goes over the Nova link. Then set two option bytes on production boxes:

* **RDP level 1** (read-out protection): nobody can read the firmware out with an ST-Link.
* **SEC_SIZE = 22 pages** (the first 44 KB: bootloader + its pages) as the **securable area**. The
  bootloader locks it (SEC_PROT) just before starting any firmware, so neither your firmware nor a
  developer's can change the certificate, the lease, the start counter or the revoked list.
  **Without this, a developer's firmware could reset its own lease.** A board with SEC_SIZE set never
  starts firmware with the area open: if SEC_PROT doesn't take, the bootloader resets instead, so check
  right after setting it that the firmware still starts. [verify on a board before the first developer
  certificate]

**nRF9151 (SuperNova, Nova Light), the last step on a board that leaves your hands:** close the debug port. Nothing
in the firmware does it: until this step anyone with a probe can read the settings (paired phones, counters)
and write any image. Not on bench boards: afterwards only a full erase (`probe-rs erase --allow-erase-all`,
which also removes the bootloader, the calibration and the pairings) opens it again. Commands and the check:
[light-bringup.md](light-bringup.md), section 8.

## How it works

Flash, the same on the supervisor and the video card (both STM32G0B1, 128 KB):

| Address | Size | What |
| --- | --- | --- |
| 0x0000 | 36 KB | Bootloader (`fw/boot`: supervisor 30.7 KB, card 32.7 KB) — securable area |
| 0x9000 | 8 KB | Bootloader pages: developer certificate, lease token, developer start counter, revoked serials — securable area |
| 0xB000 | 76 KB | Signed app: 256-byte header area, then the app (built with `CONFIG_ROM_START_OFFSET=0x100`; supervisor 44 KB, card 34 KB today) |
| 0x1E000 | 8 KB | The app's own settings |

* **Image:** a 64-byte header (target chip, version, size, who signed it), a 64-byte EdDSA signature
  over BLAKE2b(header + app), then the app. Monocypher (public domain / BSD) does the cryptography.
* **Certificate:** 160 bytes: holder, serial, device UID, the developer's public key, which chips it
  covers, signed by the owner key.
* **Every start:** the bootloader sends one HELLO (device ID, firmware, certificate, developer starts,
  lease, and whether it may start) and listens 300 ms for renewal / revocation tokens. The Nova app
  (your Android app, not the developer's firmware) records the HELLO, checks in with the server, and
  passes tokens back in that window. Then the bootloader applies the rules: signature, not revoked,
  lease not used up; a developer start is counted; the securable area is locked; the app starts.
* **Lease tokens:** 96 bytes: renew (certificate serial, device, "starts allowed until N") or revoke,
  signed by the lease key (or the owner key). Only newer renewals are kept. The server renews when half
  the lease is used, up to 200 developer starts a day per certificate (two whole leases, if that is more). If a box can't reach the server, the developer's firmware stops starting when the
  lease runs out (the box then shows the factory picture and waits for a renewal; your firmware can be
  put back with `flash` at any time).
* **Updating:** the tool sends BOOT_ENTER over the Nova link; the app sets a flag that survives a reset
  and restarts. The bootloader sees the flag and waits: HELLO twice a second, then BEGIN (header,
  erases the slot), DATA (256 bytes at a time, each acknowledged), END (signature check: a failed image
  is erased at once), RUN. An interrupted update leaves no valid image, so the bootloader just waits
  for the next attempt: **it can't brick the box.** An upload that stops for 90 s is given up, and a new
  BOOT_ENTER starts over at once. With a valid image installed and no update message for 3 minutes the
  bootloader starts it again (asked for an update that never came); the Nova app's heartbeats don't count.
  `python3 fw/boot/tests/run_host.py` checks these times on a PC.
* **Power during an update:** the 5 V rail switches off whenever the MCU resets (pull-up on SUP_5V_OFF).
  The app keeps a "rails on" flag in a backup register; the bootloader's first instruction turns the
  rails back on when it is set, so the compute module never loses power mid-update. With no valid
  image and the module off, the bootloader powers it and presses its power button. If nobody updates
  for 10 minutes with the car off, it switches the rails off again to protect the 12 V battery, and
  powers and presses again when the car is switched on.
* **Safety:** the bootloader holds the takeover lines low (factory picture) and CAN transmit off the
  whole time. The hardware relays default to the factory picture as well.
* **Start-up time:** checking the signature takes roughly a second on this chip at every start. The
  factory picture is shown meanwhile.

## The video card

The card's MCU (also an STM32G0B1) has the same bootloader, the same image format and the same rules:
its own device ID, its own developer certificate (a certificate covers one chip; a developer who needs
both gets two), its own lease and revocation list.

* **Link:** the card has no direct line to the compute module, so its bootloader is an I2C target at
  0x41 on the card bus (the card's app is 0x40), and the supervisor relays: Nova link CARD_BL (0x5A,
  a bootloader message) and CARD_BL_REPLY (0x5B, its answer or HELLO).
* **Into update mode:** the supervisor pulses the card's reset line (CARD_RST_N) and says BOOT_ENTER in
  the card bootloader's start window. That works whatever firmware the card runs. Revocations for the
  card reach it the same way, at once.
* **Start window:** 1 s on the card (the HELLO goes through the supervisor to the compute module and
  the tokens come back the same way). The relays stay on the factory picture meanwhile: the card's
  bootloader holds CARD_READY low and both FPD-Link chips powered down.
* **Tool:** `novaboot.py --card info|flash|unlock|lock|deliver /dev/ttyNova ...`
* This relay is part of **your** supervisor firmware. A developer who also replaces the supervisor
  firmware controls the relay too; the card's bootloader still enforces its own rules at every start.

## Self-updates (everything on the box)

Releases live on hardware.oceanlive.org (Fisker-Ocean-Apps `hardware/src/releases.ts`, files in the R2
bucket `nova-releases`). You publish them in **/admin → Releases**; boxes find them by themselves.

| What | You publish | The box | When it installs |
| --- | --- | --- | --- |
| Supervisor firmware | an owner-signed `.nova` (`novaboot.py sign --target supervisor`); the server checks the signature and refuses developer-signed ones | the Nova app flashes it over the Nova link (`android/.../link/Flasher.kt`), the same steps as `novaboot.py flash` | in Park; ~20 s of factory picture |
| Video card firmware | the same with `--target card` | the same, relayed by the supervisor | in Park, before the supervisor |
| The Nova app | the APK and its versionCode | PackageInstaller: silent as a privileged app in the Nova image, otherwise Android asks once | in Park; the app restarts |
| Android | an A/B OTA zip, uploaded to R2 with `wrangler r2 object put nova-releases/ota/<name>.zip --file ...` (too big for /admin), then registered in /admin with its `ro.build.date.utc` | update_engine streams payload.bin from the server into the other slot | in the background, any time; it takes effect the next time the box starts (when the car wakes) |

* Every box checks every 6 hours (Settings → Updates: on/off, and **beta** for early releases).
* Downloads are checked (size and SHA-256), and firmware is checked again by the bootloader's
  signature check, so a bad server or download can't install anything you didn't sign.
* **A developer's firmware is never replaced automatically**: boxes running a developer build skip that
  chip's updates (put your firmware back with `novaboot.py flash` or revoke the certificate).
* A failed firmware update leaves the bootloader waiting; the app tries again after 5, 15, 30, then every
  60 minutes. A supervisor left without working firmware can't report the gear, so it is updated without
  one (the factory picture is on screen then). The app never puts an older version, or the same one, over
  working firmware: it checks what the bootloader's HELLO says before anything is erased. Android updates
  are A/B: if the new system fails to start, the box falls back to the old one by itself.
* Retire a release in /admin to stop offering it (boxes that have it keep it).

Needs on the server: the R2 bucket `nova-releases` (`wrangler r2 bucket create nova-releases`), OWNER_PUB
set, and a deploy (D1 migration 0003). Needs in the Nova system image: the app as a privileged app with
INSTALL_PACKAGES and ACCESS_UPDATE_ENGINE (docs/nova-app.md), and the image's OTA key (Android's own
signing of system updates, separate from the Nova keys).

## The nRF9151: one firmware, two builds

| Build | Board | Release target (its own button in /admin) |
| --- | --- | --- |
| **SuperNova build** | the nRF9151 inside SuperNova | `nrf-nova` |
| **Light build** | a Nova Light board | `nrf-light` |

Same Nova firmware (docs/nrf.md), different pins and features. The server and the Nova app offer each board
only its own build. The bootloader doesn't check this: it takes any owner-signed image for chip 3, so upload
each build with its own button. Only a SuperNova has its nRF9151 on the Nova app's link, so the Nova app installs `nrf-nova`
(`NrfLine` in `android/.../update/Updater.kt`). Flare and Quasar pair with a separate Nova Light,
which is not on their link.

Both are owner-signed `.nova` images for chip 3 (`novaboot.py sign --target nrf`, from the build's
`merged.hex`; the header area is 0x200 on this chip). The Nova app updates SuperNova's nRF9151 over its
own UART (SMARC SER2), the same steps as the supervisor. Developer certificates and leases work on it
unchanged. A Nova Light has no compute module: it downloads its updates itself over LTE into a
staging area, and its bootloader installs them (docs/nrf.md, "Updates over LTE"). An install that failed half way is
tried again after a minute, then 2, 4, ... up to an hour apart: there is no host to repair it.

**Bootloader:** `fw/boot` with `board_nrf.c` (built with the nRF Connect SDK, docs/nrf.md). Before
starting the image it locks the boot area (bootloader + its pages, 64 KB) with the SPU: no read, write
or execute until reset, the nRF9151's equivalent of the STM32 securable area. Then it starts TF-M.

**Later:** the nRF9151 has its own LTE, so it could also fetch its updates while the car sleeps; and
its modem firmware (Nordic's, inside the chip) updates with Nordic's signed delta images.

## Limits of remote revocation

The bootloader is in charge only while the supervisor starts. Once a developer's firmware runs, it
controls the chip until the next reset. So:

* A revocation **reaches the box at its next check-in** (at every supervisor start, and every 6 hours
  while running), and **takes effect at the next start of the supervisor**. The Nova app asks the
  supervisor to restart at once (BOOT_ENTER); standard firmware does. A developer build that drops
  that handler keeps running **until the supervisor next resets** (12 V loss, watchdog, or an update),
  and then won't start again.
* The usage data comes from the bootloader (trustworthy at each start, once the securable area is set)
  and from your Android app. The server can't tell a real box from someone replaying its check-ins, so
  treat the counts as what the box says, not proof.
* Certificates made with `--lease 0` never expire and can only be revoked on the box itself
  (`deliver` with a revocation; `lock` only removes it until it is installed again). Use a lease for
  everyone outside your own bench.

## What a developer certificate does not do

A developer's firmware runs with the same access as yours: it could change how the takeover behaves.
The hardware still defaults to the factory picture without power, and reverse/camera rules live in
your firmware, which their build replaces. Only issue certificates to people you trust with that, and
state the terms (no redistribution, their responsibility) in writing; the repository licence already
forbids using the code without permission.
