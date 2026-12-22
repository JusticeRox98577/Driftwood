# Ocean Live device: OTA updates

Date: 2026-11-18. Status: design for the parallel builds (firmware in `device/firmware`, server in `ask-proxy`). Nothing here is built or deployed. Owner request (2026-11-18): "it should also support OTA updates". That means signed updates over the air for the application (through MCUboot) and for the modem firmware where that is possible, inside the 1NCE data budget, without draining the 12V battery and without keeping the car awake.

This document is the reference for OTA. The device-server contract for it is in `protocol-v1.md` (3.3, 3.4, 3.7, 3.9, 4.4, 5.1, 7, 8, 9). Build, signing, key and release steps are private and live in `ops/device-ota-release.md`.

How to read this:
- **UNVERIFIED** means no official source or measurement confirms it yet. Nothing in this design has been built: the nRF Connect SDK is not installed on this PC. Section 12 lists everything to check.
- **Judgement** marks a number chosen as a starting value.
- "Device" is the Ocean Live hardware. "Image" is a signed MCUboot application image (TF-M plus the application). "Delta" is a Nordic modem delta update file.

---

## 0. Decisions at a glance

| Topic | Decision | Section |
|---|---|---|
| Where the new image is stored | **Internal flash, dual slot.** Two 408 KB slots (0x66000), largest image 409,600 B. U15 is not used for OTA | 2 |
| Partition layout | Fixed table in Section 2.2. It can never change once the first production MCUboot is flashed | 2.2 |
| Bootloader | MCUboot through sysbuild, **swap using move** (power-fail safe, can revert), **ECDSA P-256** signatures, the owner's key only. MCUboot is not updatable (no NSIB) | 3 |
| Development key | A release build with the MCUboot default key, or with any key whose public half does not match `keys/ota-signing-pub.pem`, stops at configure time. The server also refuses any image not signed with the production key | 3.2, 6.3 |
| Downgrades | The application refuses any offer whose version is not above the running one, and checks the image header before it asks MCUboot to install. MCUboot's security-counter check is added only if bench test B4 passes before MCUboot is frozen. No OTP hardware counters | 3.3 |
| New image start | Test mode. It keeps the CAN domain off until it confirms itself. It confirms after its self-checks and one verified server reply. Any reset before that (crash, watchdog, power loss) makes MCUboot put the old image back | 4.6 |
| Failed boots | One. MCUboot reverts after the first reset of an unconfirmed image. A release gets at most 2 install attempts per device, then it is blocked on that device | 4.6 |
| Download | Only inside a check-in that has just got a verified 200 reply, on the same TLS connection, while the car is AWAKE. Never its own connection, never its own retry | 4.3 |
| Install | Only when PARKED, CAN domain off, pin 16 at or above 12.2 V and at least 0.6 V above the self-protect cutoff, within 10 min of a verified reply. Never in PROTECT, never during a check-in or a CAN session | 4.5 |
| Transfer | Our own HTTPS client: `GET /device/v1/firmware/<rid>` with `Range` (64 KiB pieces), MAC'd like a frame. Progress and a SHA-256 state kept in NVS. SHA-256 and size checked before MCUboot is asked to install | 4.3, 4.4 |
| Modem | **Delta updates in scope** (Nordic delta files, modem DFU area, no app flash used). **Full modem updates out** (need 4 MB external flash on an always-reachable rail) | 9 |
| Data | App update about 333 kB on the air (443 kB at most). Device cap 4,000 kB of OTA a calendar year, 1,000 kB a day. Worst case for the SIM's 123 months: 473 MB of 500 MB | 7 |
| Server | Releases table with targeting (hw_rev, variant, channel, min version, modem from-version), rollout percent by a stable hash of the device ID, statuses draft / active / paused / revoked. Firmware files in a private R2 bucket. Revoke withdraws a release at the next check-in and makes devices on trial revert | 6 |
| Board | **No board change needed** | 2.3 |

---

## 1. Rules this design follows

From `design-v0.1.md` (Sections 7.5 and 10), the firmware README ("Safety guarantees", "No reconnect loops"), `protocol-v1.md` and `sim-1nce.md`:

1. Never wake the car or keep it awake. The CAN domain (and with it U15, the 8 MB NOR on 3V3_CAN) is powered only in the car state machine's AWAKE state.
2. CAN stays listen-only. OTA must not weaken any of the six no-transmit layers.
3. Back-powering rule (design 7.5) for any code that touches the CAN domain or U15.
4. No reconnect loops: one retry per slot, bounded back-offs, 1NCE No-Harm-to-Network (no attach storms).
5. No OTA download or install in PROTECT or below the self-protect cutoff.
6. 1NCE: 500 MB for up to 123 months, every byte counted both ways, each PDP session rounded up to whole kB.
7. The owner generates and holds the signing key. Nothing in this project generates, prints or stores it.

How this design keeps rules 1-3 simple: **OTA never touches the CAN domain or U15.** The new image is stored in internal flash. Downloads happen during check-ins, and the firmware already switches the CAN domain off for every check-in. Installs happen only when the car is PARKED, so the domain is off anyway. MCUboot configures no GPIO. And an image on trial cannot power the domain at all.

---

## 2. Where the new image is stored

### 2.1 Size estimate

The nRF9151 has 1 MB of flash in 4 KB pages, with 32 KB security (SPU) regions. Secure and non-secure partitions may not share a 32 KB region (Nordic, "Configuring partitions on an nRF91 Series device"; "TF-M memory partitioning": nRF91 ROM granularity 32 kB).

| Part | Estimate | Basis |
|---|---|---|
| MCUboot (ECDSA P-256 on the CC310, no serial recovery, no log) | 30-45 KB, partition 48 KB (0xC000) | NCS default MCUboot partition for nRF91. **UNVERIFIED** until built |
| TF-M, profile not set, crypto + internal trusted storage + platform (as `prj.conf` has it) | 80-110 KB | Nordic's TF-M partitioning page shows 78,732 B for TF-M on an nRF54L15. TF-M's partition defaults to 256 KB unless the minimal profile is used (32 KB): the default is far too big, so the layout sets it. **UNVERIFIED** |
| Application (Zephyr, nrf_modem, LTE link control, offloaded TLS sockets, NVS, SPI/ADC/GPIO, our logic, OTA glue) | 170-230 KB with logging; 15-30 KB less with `CONFIG_LOG=n` | Judgement from comparable nRF91 applications. **UNVERIFIED** |
| Signed image file | 282-342 KB | 512 B header + the TF-M partition (the `.bin` is padded with 0xFF up to the application's start) + application + about 0.3 KB of TLVs |
| Largest image a 408 KB slot takes in swap-using-move | 409,600 B (400 KB) | MCUboot: `(N - 1) x sector size - trailer sectors`, N = 102 sectors of 4 KB, one trailer sector |

Headroom: 68-128 KB (17-31 %) for 10 years of fixes and features.

### 2.2 Partition table (fixed for the device's life)

MCUboot is built once, at the factory, with this table compiled in. It cannot be updated in the field (no nRF Secure Immutable Bootloader). So the slot boundaries, MCUboot itself, `tfm_storage` and `nonsecure_storage` may **never** move after the first production MCUboot is flashed. Every later build, with any NCS version, must use exactly these addresses.

| Partition | Start | End | Size | SPU | Contents |
|---|---|---|---|---|---|
| `mcuboot` | 0x00000 | 0x0C000 | 48 KB | secure | MCUboot with the production public key |
| `mcuboot_primary` (slot 0) | 0x0C000 | 0x72000 | 408 KB (0x66000) | | The running image |
| - `mcuboot_pad` | 0x0C000 | 0x0C200 | 512 B | secure | Image header |
| - `tfm` | 0x0C200 | 0x28000 | 111.5 KB | secure | TF-M |
| - `app` | 0x28000 | 0x72000 | 296 KB | non-secure | Application; the image trailer sits in its last sector |
| `mcuboot_secondary` (slot 1) | 0x72000 | 0xD8000 | 408 KB (0x66000) | non-secure | The downloaded image; after an update, the previous one |
| `tfm_storage` | 0xD8000 | 0xE0000 | 32 KB | secure | `tfm_ps` 16 KB, `tfm_its` 8 KB (device key), `tfm_otp_nv_counters` 8 KB |
| `nonsecure_storage` | 0xE0000 | 0x100000 | 128 KB | non-secure | `ol_ring` 96 KB (0x18000) at 0xE0000, `ol_nvs` 24 KB (0x6000) at 0xF8000, 8 KB spare at 0xFE000 |

Rules:
- Every secure/non-secure boundary is on a 32 KB boundary: 0x28000, 0xD8000, 0xE0000.
- `ol_ring` and `ol_nvs` keep the sizes in today's `pm_ol.yml` (0x18000, 0x6000).
- The split between `tfm` and `app` inside slot 0 belongs to the image. A later release may move it (for example to 0x30000 if TF-M grows past 111.5 KB). MCUboot only knows the slot boundaries. Do not move it without a reason: the TF-M partition is padded in every download.
- NCS v2.9 to v3.4 use the Partition Manager: this table goes into `pm_static.yml` (it replaces the dynamic `pm_ol.yml`). NCS v3.5 removes the Partition Manager and the nRF91 layouts become devicetree partitions. Then the same addresses go into a devicetree overlay; Nordic's `scripts/pm_to_dts.py` generates one from a `pm_static.yml`. Whoever changes NCS version must diff the generated layout against this table.
- Draft `pm_static.yml` (to reconcile with the `build/partitions.yml` of the first real build; the span names are the ones NCS prints and are **UNVERIFIED**):

```yaml
mcuboot:             {address: 0x0,     end_address: 0xc000,   region: flash_primary, size: 0xc000}
mcuboot_pad:         {address: 0xc000,  end_address: 0xc200,   region: flash_primary, size: 0x200}
tfm:                 {address: 0xc200,  end_address: 0x28000,  region: flash_primary, size: 0x1be00}
app:                 {address: 0x28000, end_address: 0x72000,  region: flash_primary, size: 0x4a000}
mcuboot_primary_app: {address: 0xc200,  end_address: 0x72000,  region: flash_primary, size: 0x65e00, orig_span: [tfm, app], span: [tfm, app]}
mcuboot_primary:     {address: 0xc000,  end_address: 0x72000,  region: flash_primary, size: 0x66000, orig_span: [mcuboot_pad, mcuboot_primary_app], span: [mcuboot_pad, mcuboot_primary_app]}
mcuboot_secondary:   {address: 0x72000, end_address: 0xd8000,  region: flash_primary, size: 0x66000}
tfm_ps:              {address: 0xd8000, end_address: 0xdc000,  region: flash_primary, size: 0x4000}
tfm_its:             {address: 0xdc000, end_address: 0xde000,  region: flash_primary, size: 0x2000}
tfm_otp_nv_counters: {address: 0xde000, end_address: 0xe0000,  region: flash_primary, size: 0x2000}
tfm_storage:         {address: 0xd8000, end_address: 0xe0000,  region: flash_primary, size: 0x8000, orig_span: [tfm_ps, tfm_its, tfm_otp_nv_counters], span: [tfm_ps, tfm_its, tfm_otp_nv_counters]}
ol_ring:             {address: 0xe0000, end_address: 0xf8000,  region: flash_primary, size: 0x18000}
ol_nvs:              {address: 0xf8000, end_address: 0xfe000,  region: flash_primary, size: 0x6000}
ol_spare:            {address: 0xfe000, end_address: 0x100000, region: flash_primary, size: 0x2000}
nonsecure_storage:   {address: 0xe0000, end_address: 0x100000, region: flash_primary, size: 0x20000, orig_span: [ol_ring, ol_nvs, ol_spare], span: [ol_ring, ol_nvs, ol_spare]}
# Copy the generated tfm_secure / tfm_nonsecure spans and the SRAM partitions (sram_primary, tfm_sram,
# nrf_modem_lib_*) unchanged from build/partitions.yml.
```

### 2.3 Why not U15

U15 is 8 MB, enough for any image, but it sits on 3V3_CAN, which is powered only while CAN_PWR_EN (P0.03) is high.

- MCUboot reads the trailer of the secondary slot on **every** boot to decide whether to swap, test or revert (MCUboot design: swap type from both trailers). With slot 1 on U15, MCUboot itself would have to power the CAN domain at every reset: brownouts in self-protect, watchdog resets and resets while the car sleeps included. That powers four MCP2518FDs and four transceivers on the car's buses while the car may be asleep, against rule 1.
- The swap itself writes both slots for 30-60 s, so the domain would be on for the whole swap, again possibly while the car sleeps.
- MCUboot would need its own power-domain code that follows the back-powering rule (every CS, INT, FLASH_CS and SPI pin disconnected before CAN_PWR_EN goes low; all chip selects high before the bus runs), and a hook in the slot logic so it powers U15 only when a flag says an upgrade or revert is pending. That is custom bootloader code that can never be fixed in the field.
- Internal flash fits the image with 17-31 % headroom.

So the internal dual slot keeps the car-sleep and back-power rules exactly as they are, and MCUboot never touches a CAN-domain pin. **No board change is needed.** CAN_PWR_EN has R16 to ground, so after any reset it reads low and the domain is off until the application powers it in AWAKE.

### 2.4 Fallback, and the exact trigger for switching

Trigger, checked once, on the first complete release build (all v1 features, OTA included, CAN variant, with the release size settings `CONFIG_LOG=n`, `CONFIG_SIZE_OPTIMIZATIONS=y`, `CONFIG_ASSERT=n`) and **before** the first production MCUboot is flashed:

- If the signed image is above **337,920 B (330 KB, 82.5 % of 409,600 B)**, do not freeze the layout. First cut size: TF-M partition down to its real size rounded up to 32 KB (it is padded in every image), PS partition off, the CC310 crypto driver only, fewer root CAs. If it is still above 330 KB, switch to the U15 design: secondary slot on U15 and an MCUboot board hook that powers the CAN domain only when the application left an "upgrade or revert pending" flag in a retained register or a reserved internal flash page, with the full back-powering sequence. That needs its own design review and bench tests 3a and 4 repeated with MCUboot.
- After the first production MCUboot is flashed, the layout cannot change. Every release image must stay at or below 409,600 B. The build and the release steps check this (Section 10, ops).

---

## 3. Bootloader: MCUboot

### 3.1 Settings

| Item | Setting | Notes |
|---|---|---|
| Enable | `SB_CONFIG_BOOTLOADER_MCUBOOT=y` in the application's `sysbuild.conf` | NCS "Enabling a bootloader chain using sysbuild" |
| Mode | `SB_CONFIG_MCUBOOT_MODE_SWAP_USING_MOVE=y` (MCUboot `CONFIG_BOOT_SWAP_USING_MOVE`) | No scratch partition. Power-fail safe: the swap status in the trailers lets MCUboot resume after a reset in the middle of a swap (MCUboot design). Swap using offset is newer, but it has no sysbuild option in NCS's table and DevZone reports NCS's DFU code does not handle it (**UNVERIFIED**). Overwrite-only cannot revert, so it is out |
| Signature | `SB_CONFIG_BOOT_SIGNATURE_TYPE_ECDSA_P256=y` | 64-byte signature, verified on the CC310 (`BOOT_ECDSA_CC310` in MCUboot's Kconfig; that NCS picks it by default on nRF91 is **UNVERIFIED**). RSA is larger and slower; Ed25519 has no hardware help on the nRF9151 |
| Key | `SB_CONFIG_BOOT_SIGNATURE_KEY_FILE` = absolute path to the owner's private key, on the build command line, only for release builds | NCS: "The path of the key must be an absolute path". Without it MCUboot uses its default `root-ec-p256.pem` (MCUboot Kconfig), which is public |
| Encryption | Off | The images hold no secrets (the device key lives in TF-M storage, not in the image). Saves flash and a key to manage |
| Primary validation | `CONFIG_BOOT_VALIDATE_SLOT0=y` (MCUboot default) | Signature checked at every boot, a few hundred ms (**UNVERIFIED**) |
| Watchdog | `CONFIG_BOOT_WATCHDOG_FEED=y` (MCUboot default on Nordic; uses the nrfx WDT driver) | The application's hardware watchdog keeps running into MCUboot after a soft reset (**UNVERIFIED** for the nRF9151), and a swap takes 30-60 s |
| Logs, serial recovery, LED indication | All off: `CONFIG_LOG=n`, `CONFIG_SERIAL=n`, `CONFIG_UART_CONSOLE=n`, `CONFIG_MCUBOOT_SERIAL=n`, `CONFIG_MCUBOOT_INDICATION_LED=n` | Several nRF9151 DK pins for LEDs, buttons and UARTs are CAN pins on this board (design 14.10 item 6). MCUboot configures no GPIO at all |
| Where | `sysbuild.conf`, `sysbuild/mcuboot.conf` (Kconfig fragment), `sysbuild/mcuboot.overlay` (devicetree: UARTs, LEDs and buttons disabled) | NCS: "add a `sysbuild/mcuboot.conf` Kconfig fragment file" |

Image version: MCUboot's header carries major, minor, revision and build number. The firmware uses the `VERSION` file: `VERSION_MAJOR.VERSION_MINOR.PATCHLEVEL+VERSION_TWEAK`, and `VERSION_TWEAK` goes up by one for every release (it is the build number MCUboot sees). That the NCS signing step takes the version from `VERSION` (`CONFIG_MCUBOOT_IMGTOOL_SIGN_VERSION` defaulting to the tweak string) is **UNVERIFIED**; the application build checks the two are equal (Section 10).

### 3.2 Release-build guard (no development key)

The application gets a sysbuild option `OL_RELEASE` (`Kconfig.sysbuild`) and a `sysbuild.cmake` that runs at configure time. With `SB_CONFIG_OL_RELEASE=y` the build stops (`FATAL_ERROR`) unless all of these hold:

1. `SB_CONFIG_BOOTLOADER_MCUBOOT`, `SB_CONFIG_MCUBOOT_MODE_SWAP_USING_MOVE` and `SB_CONFIG_BOOT_SIGNATURE_TYPE_ECDSA_P256` are set.
2. `SB_CONFIG_BOOT_SIGNATURE_KEY_FILE` is set, is an absolute path, exists, is not named `root-*.pem`, and is not inside the MCUboot module directory.
3. The public half of that key (`imgtool getpub`) equals the committed `device/firmware/keys/ota-signing-pub.pem` byte for byte. This also catches a stray test key.
4. The application is not the factory image (`CONFIG_OL_FACTORY_SHELL=n`).

A development build (no `OL_RELEASE`) may use the default key for bench DKs. Such an image cannot reach a production device: production MCUboot rejects it, and the server refuses to store any image whose signature does not verify with the production public key (6.3).

### 3.3 Downgrade prevention

- Nordic's NCS docs list MCUboot's software version check (`CONFIG_MCUBOOT_DOWNGRADE_PREVENTION`) only together with overwrite-only mode, which cannot revert. Upstream MCUboot now also has `CONFIG_MCUBOOT_DOWNGRADE_PREVENTION_SECURITY_COUNTER` for the swap modes. Whether the MCUboot in the NCS version used for production supports it with swap using move is **UNVERIFIED**.
- Hardware counters (`SB_CONFIG_MCUBOOT_HARDWARE_DOWNGRADE_PREVENTION`) write slots in the one-time-programmable UICR area, a limited number of times, and are not confirmed on the nRF9151 with TF-M and swap using move. Not used.

Decision:
1. **Always (application):** an offer is accepted only if its version (major, minor, revision, build) is strictly above the running one. Before asking MCUboot to install, the application reads the MCUboot header in slot 1 and requires the same version as the offer. The offer itself arrives in a MAC'd reply. So the only path that installs anything is the application's, and it never takes an older image.
2. **Server:** refuses to create a release at or below `0.0.x` (factory images use 0.0.x), and never offers a version that is not above the device's running version.
3. **MCUboot, only if bench test B4 passes** before MCUboot is frozen: `CONFIG_MCUBOOT_DOWNGRADE_PREVENTION=y` and `CONFIG_MCUBOOT_DOWNGRADE_PREVENTION_SECURITY_COUNTER=y`, with a security counter in every image (`--security-counter` through `CONFIG_MCUBOOT_EXTRA_IMGTOOL_ARGS`). The counter is a "security epoch": it starts at 1 and goes up only when an older image must be locked out for a security reason, not with every release. If B4 fails, MCUboot ships without it and points 1 and 2 carry the rule.

Residual risk: someone with SWD access could write an old image. APPROTECT must be closed by hand as the last factory step (no firmware does it; driftwood/docs/light-bringup.md, section 8); until then the port is open. Opening it again erases the whole chip.

### 3.4 MCUboot and the CAN domain

- After any reset every nRF9151 GPIO is an input with nothing connected, and R16 holds CAN_PWR_EN low. MCUboot configures no GPIO, so during a swap the CAN domain is off and no pin can drive into it. The back-powering rule holds without any code.
- Before the install reboot the application has already switched the domain off (PARKED), with the usual order.
- Bench check (B5): scope P0.03 and the CS lines through a full install (application reboot, swap, new image boot, trial, confirm). P0.03 must stay low until the application's first AWAKE power-up after confirmation.

---

## 4. Device OTA state machine

### 4.1 States and the persisted record

One OTA job at a time. The state lives in a new NVS record, `OL_NVS_OTA = 8` (`ol_ota_rec_t`, magic `"OLO1"`), written at every state change and after every 64 KiB piece.

| Code | State | Meaning |
|---|---|---|
| 0 | IDLE | No job |
| 1 | OFFERED | Offer accepted, waiting for a download window |
| 2 | DOWNLOADING | Some bytes stored (`off` > 0) |
| 3 | READY | Whole file stored, size and SHA-256 match, header checked (app) |
| 4 | INSTALLING | Upgrade requested and reboot started (app), or modem update scheduled |
| 5 | TRIAL | New image (or new modem firmware) running, not confirmed |
| 6 | CONFIRMED | New image confirmed (final) |
| 7 | REVERTED | Reverted, one more install attempt left; behaves like READY |
| 8 | FAILED | Given up on this release (final); release blocked on this device |
| 9 | WITHDRAWN | Server withdrew the release, or answered 410 (final) |

Record fields: `rid`, `kind` (1 app, 2 modem), offered version `[major, minor, rev, build]`, `size`, `sha256[32]`, modem `from` and `to` strings (32 B each), `state`, `off` (bytes stored, a multiple of 64 KiB while downloading), SHA-256 running state (for modem deltas), `air_bytes` for this release, `tries` (install attempts), `why` (reason code), `revert_why` (set by a trial image before it reboots), `install_t` (Unix s of the install request), OTA counters (`year`, `year_kb`, `day`, `day_kb`, `day_radio_s`, `day_installs`), `err_checkins` (check-ins in a row with an OTA error and no progress), `backoff_until_t`, `blocked[4]` (release IDs this device gave up on), `report_due` (a final state not yet delivered).

Reason codes (`why`, also event v2):

| Code | Name | When |
|---|---|---|
| 0 | none | |
| 1 | hash | Size or SHA-256 differs from the offer after the download |
| 2 | image | Not usable on this device: bad MCUboot header, header version differs from the offer, too large for slot 1, wrong variant or hw_rev; modem: wrong from-version, larger than the modem DFU area |
| 3 | flash | Erase, write or read error in slot 1, a modem DFU write error, or confirming failed 3 times |
| 4 | boot_rejected | MCUboot did not run the new image (validation or signature failed; MCUboot erases it) |
| 5 | trial_reset | Reset before the new image confirmed itself (crash, watchdog, power loss) |
| 6 | trial_no_server | No verified reply within the trial limits (4.6) |
| 7 | self_check | A trial self-check failed |
| 8 | withdrawn | The server withdrew the release |
| 9 | bytes | Per-release byte cap reached |
| 10 | tries | Install attempts used up |
| 11 | modem_result | Modem DFU result was an error, or `AT+CGMR` after the update is not the offered version |
| 12 | downgrade | Offered version not above the running one |
| 13 | http | Server answered 410, or 416 twice, for this release |

State diagram (app image):

```
            offer (verified reply)
  IDLE / final ---------------------> OFFERED --download window--> DOWNLOADING --last byte--> verify
       ^                                 |                            |                        |
       |                              withdraw / 410              withdraw / 410 / byte cap    | ok      | bad
       |                                 v                            v                        v         v
       |                             WITHDRAWN                  WITHDRAWN / FAILED           READY    restart once, then FAILED(1)
       |                                                                                       |
       |                                                       install window, re-hash ok      v
       |                                                                                  INSTALLING --reboot--> MCUboot test swap
       |                                                                                                              |
       |      old image boots, image never ran: FAILED(4)  <------------------------------------------ rejected ----+
       |                                                                                                              v
       |                                                                                                            TRIAL (new image, CAN off)
       |                                     self-checks ok + verified reply, no withdraw --> CONFIRMED (CAN allowed)
       |                                     reset / self-check / withdraw / trial limits --> MCUboot reverts --> old image:
       +------------------------------------------------------------------- tries < 2 and why 5 or 6: REVERTED (= READY again)
                                                                             else FAILED, rid blocked
```

### 4.2 Offers

An offer is down key 10 in a verified reply (MAC and `dseq` checked first, as for every reply). Rules, in `ol_ota_on_offer()`:

- Kind 0 (withdraw) for the current `rid`: OFFERED, DOWNLOADING, READY or REVERTED become WITHDRAWN (why 8). TRIAL does not confirm; it reboots and reverts (why 8). Final states: nothing.
- Kind 1 or 2 with the current `rid`: no change (the server may send it again).
- Kind 1 or 2 with a new `rid`: accepted when the state is IDLE or final, or OFFERED / DOWNLOADING / READY / REVERTED of an older job (that job is dropped, its progress discarded, no event). Ignored during INSTALLING and TRIAL.
- Accepted only if: `rid` is not in `blocked[]`; kind 1: version above the running version (else why 12, reported, not stored as a job), size 1,024-409,600 B, variant equal to this build's (offer key 8, if present), this device's hw_rev in the offer's list (key 9, if present); kind 2: built with `CONFIG_OL_OTA_MODEM`, the modem's `AT+CGMR` text equal to the offer's from-version, size at most `nrf_modem_delta_dfu_area()` (checked at the first download).
- A malformed key 10 is skipped and the rest of the reply is applied (the same idea as the refused hello in P4.1: one bad field must not stop uploads).
- Acceptance logs event 17 (`ota_offered`, v1 = rid, v2 = kind) and stores the record.

### 4.3 Download

**Window.** `ol_ota_may_download()` returns true only if all of these hold:

| # | Condition | Why |
|---|---|---|
| 1 | Inside a check-in, after its last ingest frame got a verified 200, on the same TLS connection | Piggy-backs on a check-in the scheduler already started. No extra attach, no extra TLS handshake, no own connection |
| 2 | Car state AWAKE, and no CAN-dip cut since the last stored reading | Pin 16 is at or above the awake threshold (13.0 V default, settings range 12.8-13.8 V): the car's DC-DC is charging and carries the radio energy. That is at least 0.8 V above any allowed self-protect cutoff (11.0-12.0 V) |
| 3 | Clock known (server time) | Daily and yearly caps need dates |
| 4 | State OFFERED, DOWNLOADING or (modem) a partial delta; not TRIAL | A trial image downloads nothing |
| 5 | Not in the OTA back-off (`backoff_until_t`) | 3 check-ins in a row with an OTA error and no progress: no OTA for 24 h |
| 6 | Caps not reached: this check-in 120 s of OTA transfer; today (UTC) 600 s and 1,000 kB; this calendar year (UTC) 4,000 kB; this release 2 x size + 64 KiB on the air | Bounded radio time and data; a corrupt download can restart once, not forever |

The CAN domain is always off during a check-in (existing rule), so a download never overlaps a CAN session. A check-in that carries OTA lasts at most 120 s longer, which also shortens that awake period's CAN coverage by at most 2 min.

**Connection.** The last ingest frame is sent without `Connection: close` when an OTA job is waiting and conditions 2-6 hold. If the reply is not a verified 200, the device closes the connection as today and downloads nothing. Then `GET /device/v1/firmware/<rid>` requests follow on the same connection, 65,536 bytes each (`Range: bytes=<off>-<off+65535>`), the last one with `Connection: close`. Each request carries its own MAC with a fresh frame counter (protocol 4.4).

**Errors.** Any network error, timeout, unexpected status or a `Content-Range` that does not start at the requested byte or does not name the offered size ends OTA for this check-in. There is no retry inside the check-in and no extra check-in for OTA. The ingest result of the check-in is unchanged, so OTA never arms a scheduler retry. 410: WITHDRAWN (why 13). 416: restart from 0 once, the second time FAILED (why 13). 429: no OTA before `Retry-After` (at most 24 h).

**Writing (app).** Zephyr `stream_flash` on the `mcuboot_secondary` flash area with `CONFIG_STREAM_FLASH_ERASE=y`: each 4 KB page is erased right before its first write. Pieces start at multiples of 64 KiB, so a resumed piece always starts on a page boundary and its pages are erased again first. After each complete piece: flush, then store `off` and the counters in NVS. A reset in the middle of a piece repeats that piece only (at most 64 KiB).

**Writing (modem).** `nrf_modem_delta_dfu_offset()` first. `NRF_MODEM_DELTA_DFU_OFFSET_DIRTY`: `nrf_modem_delta_dfu_erase()` and poll the offset until it is 0 (at most 60 s, then stop for this check-in). Then `nrf_modem_delta_dfu_write_init()`, `nrf_modem_delta_dfu_write()` per received block, `nrf_modem_delta_dfu_write_done()` at the end of every check-in's OTA part (it frees modem RAM). The modem's offset is the truth: if it is ahead of the stored `off` (a reset in the middle of a piece), the device requests from `off`, feeds bytes `[off, modem offset)` to the SHA-256 only, and writes the rest. If it is behind, erase and start again (counts toward the byte cap).

**Why not the NCS `fota_download` / `downloader` libraries or `dfu_target_mcuboot`.** They open their own socket and TLS session (one more handshake, 2.8-6.7 kB, per download session), retry on their own, and would need a second auth scheme. `dfu_target_mcuboot` keeps its progress across resets only through the Settings subsystem (`CONFIG_SETTINGS` + `CONFIG_DFU_TARGET_STREAM_SAVE_PROGRESS`, NCS DFU target docs), which this firmware does not use. Our own client keeps the one-connection-per-check-in rule, the byte counting and the no-retry rule in code we already test.

**Byte counting.** OTA bytes are measured separately: the modem counter (`AT%XCONNSTAT`) is read before and after the OTA part, and the difference goes to the OTA counters, not to the monthly budget governor. Without the modem counter the device counts request and response bytes x 1.08. The monthly governor (3,000 kB) is not affected; OTA has its own caps (Section 7).

### 4.4 Verify

- App: when `off` reaches `size`, read slot 1 back in 4 KB pieces and hash it with the pure C SHA-256 (`ol_sha256`). Compare with the offer's SHA-256. Parse the 32-byte MCUboot header: magic `0x96f3b83d`, `hdr_size`, `img_size`, version equal to the offer's, `hdr_size + img_size` + TLV area within `size`. Pass: READY, event 18 (`ota_downloaded`, v2 = kB on the air for this release). Fail: discard and restart from 0 once (why 1 or 2), the second time FAILED.
- Modem: the SHA-256 is computed while streaming, with its state stored in NVS after every piece (64 KiB pieces keep the hash buffer empty at each boundary). Compare at the end. The modem also authenticates Nordic's delta itself when it applies it.
- The SHA-256 in the offer is protected by the reply's MAC (device key). The image signature is checked by MCUboot (owner's key). Either check alone stops a tampered file.

### 4.5 Install

**Window.** `ol_ota_may_install()` returns true only if all of these hold:

| # | Condition |
|---|---|
| 1 | State READY or REVERTED; `tries` < 2; no install yet this UTC day |
| 2 | Car state PARKED (not BOOT, AWAKE or PROTECT), and the CAN domain is off |
| 3 | The latest stored reading was measured (not skipped) and is at or above **max(12,200 mV, self-protect cutoff + 600 mV)** |
| 4 | A verified 200 reply in this boot within the last 600 s, so the network works and the new image can confirm soon. In practice: right after the flush check-in when the car goes to sleep |
| 5 | Runs on the work queue right after `checkin_fn`, never inside a check-in or a CAN watch |

**App steps.** Re-hash slot 1 and check the header again (a READY state may be days old or restored after a reset). `boot_request_upgrade(BOOT_UPGRADE_TEST)`. State INSTALLING, `install_t`, `tries + 1`, store, `ctr_save()`. Shut the modem down (`nrf_modem_lib_shutdown()`: it stores its state once). `sys_reboot(SYS_REBOOT_COLD)`. MCUboot validates slot 1 (erases it if invalid), swaps (30-60 s, **UNVERIFIED**) and starts the new image.

**Modem steps.** `nrf_modem_delta_dfu_update()` (only schedules), `nrf_modem_lib_shutdown()`, `nrf_modem_lib_init()`. The result arrives through `NRF_MODEM_LIB_ON_DFU_RES`: `NRF_MODEM_DFU_RESULT_OK` means the new firmware runs; then `AT+CGMR` must equal the offer's to-version, and the modem is configured again (system mode, PSM, APN, CA check: `modem_configure()`). State TRIAL, events 19 (v2 = 2). `AUTH_ERROR` or `UUID_ERROR`: the old firmware runs, FAILED (why 11). `INTERNAL_ERROR` or `HARDWARE_ERROR`: the modem will not boot and only a full update through the modem bootloader can fix it, which this board cannot do over the air (recovery through J4; Section 9). `VOLTAGE_LOW`: the modem retries at its next start.

Energy: the reboot, the swap and the boot check-in come from the 12V battery while the car is parked: roughly one check-in's worth (1-6 J) plus about a minute of CPU. Each install also costs one network attach.

### 4.6 Trial, confirm, revert

**At boot (new image).** `boot_is_img_confirmed()` false and `mcuboot_swap_type()` = `BOOT_SWAP_TYPE_REVERT`, with the NVS record in INSTALLING: this is a trial. State TRIAL, event 19 (`ota_installed`, v2 = 1). An unconfirmed image with swap type NONE and no INSTALLING record is a factory-flashed image: it confirms itself at once (`boot_write_img_confirmed()`). (The exact `mcuboot_swap_type()` values in both cases are **UNVERIFIED**, bench test B2.) The running version comes from `app_version.h`, because the non-secure application cannot read the header in the secure `mcuboot_pad` area.

**During the trial:**
- The CAN domain is never powered: the car state machine gets `can_fitted = false` while TRIAL. An untested image never touches the CAN domain.
- No OTA download, no install.
- The boot check-in runs as after any reset (the crash-loop guard allows it: the last boot before install had a verified reply).

**Self-checks**, all before the first check-in:
1. `store_init()` succeeded and the counters record was found with its magic (not re-initialised).
2. The reading ring mounted (`ring_ok`).
3. Device ID present and `crypto_has_key()` (TF-M still finds the device key).
4. The task watchdog runs (`wdt_main >= 0`).
5. `modem_init()` succeeded.
6. The first measurement worked (`measure_take() == 0`) and reads between 6,000 and 21,000 mV.
7. CAN variant: `can_domain_init()` succeeded (it only sets pins; the domain stays off).

**Confirm** when the self-checks passed and a verified 200 reply arrived that does not withdraw this `rid`: `boot_write_img_confirmed()`. State CONFIRMED, event 20 (`ota_confirmed`, v2 = seconds from `install_t` to now). From the next measurement on, the CAN domain follows the normal rules. If confirming fails, try again at the next verified reply; after 3 failures, revert (why 3).

**Revert** (store `revert_why`, `ctr_save()`, modem shutdown, `sys_reboot()`; MCUboot then puts the old image back because the new one is not confirmed):

| Trigger | why |
|---|---|
| A self-check failed | 7 |
| A verified reply withdraws this `rid` | 8 |
| 3 check-ins in a row that registered but got no verified 200 | 6 |
| 48 h of uptime in TRIAL without a confirmation | 6 |
| Confirming failed 3 times | 3 |
| Any reset before confirmation: crash, hang caught by the hardware watchdog (main channel 75 min, check-in channel 15 min), power loss, brownout | 5 (set by the old image) |

**Failed boots: one.** MCUboot's test swap gives the new image exactly one boot. The first reset before confirmation reverts it. The hardware watchdog turns a hang into such a reset.

**Back on the old image.** `ota_init()` finds TRIAL (the new image ran) or INSTALLING (it never ran) in the record and a running version below the offered one:
- INSTALLING: MCUboot rejected the image or never swapped. FAILED, why 4, event 22. No retry.
- TRIAL: event 21 (`ota_reverted`, v2 = `revert_why`, or 5 if none was stored). If `tries` < 2 and why is 5 or 6: REVERTED, and the next install window installs again from slot 1 after a re-hash (no new download; if the hash no longer matches, download again within the byte cap). Otherwise FAILED (why 10, or the revert reason for 7 and 8), event 22, `rid` added to `blocked[]`.

A release therefore gets at most 2 install attempts per device, and at most 1 install a day happens. Reboots caused by OTA are bounded.

A confirmed image is never reverted by MCUboot. If a confirmed release later turns out bad, the fix is a newer release. A confirmed image that cannot even check in can only be recovered through J4, and with APPROTECT that means an erase-all and re-provisioning (new device key). The confirm rule (self-checks plus a real verified server reply) is there to make that unlikely.

### 4.7 Modem delta trial

The modem has its own trial with the same shape: after `NRF_MODEM_DFU_RESULT_OK`, the new modem firmware must reach a verified 200. Revert with `nrf_modem_delta_dfu_rollback()` then `nrf_modem_lib_shutdown()` and `nrf_modem_lib_init()` (Nordic: the same delta rolls back, offline, until `nrf_modem_delta_dfu_erase()` is called) when: 2 check-ins in a row without registration (the old modem firmware registered right before the install), 3 registered check-ins without a verified 200, or 48 h. On confirmation the scratch area is left as it is; the next delta download erases it. The CAN domain is not affected by a modem trial (the application image is unchanged and confirmed).

### 4.8 What OTA never does

- Never powers the CAN domain or U15, and never touches a CAN-domain pin.
- Never adds a CAN transmit path. The six no-transmit layers are compile-time and write-guard properties of the image; every release is built from a commit whose host tests pass (ops checklist) and signed by the owner only. No offer field can enable anything on CAN.
- Never opens a connection or attaches to the network on its own. Never retries inside a check-in. Never runs in PROTECT, BOOT, or below the install floor.
- Never parses a remote command (down key 20 stays unread).
- Never changes the settings, the counters or the data in the ring.

### 4.9 Rules every release must follow (image compatibility)

Both images share NVS, the reading ring and TF-M's storage, and a revert puts the old image back on data the new one wrote.

1. NVS record IDs are never renumbered or reused (already a rule in `app.h`).
2. A record's layout only grows at the end. Every reader accepts a record **at least** as long as its struct and uses the known prefix (today `load_state()` requires exactly `sizeof`, and Zephyr's `nvs_read` returns the stored length when it is longer: an old image would then re-initialise its counters. This must change in the first OTA-capable firmware, before production).
3. A new meaning gets a new record ID, not a changed field.
4. The ring format (`ol_ring`) and the discovery-log format do not change without a new partition or a migration that runs only after confirmation.
5. Format migrations run only after the new image is confirmed.
6. Bench check B6 for every release: install N+1, let it run, force a revert, and check that image N keeps its counters (same epoch, frame counter continues, no 409), settings and readings.
7. An NCS upgrade between releases (TF-M inside the image changes) needs check B7: the device key still works after the update (`crypto_has_key()` and a verified check-in). The trial self-check 3 reverts if it does not.

---

## 5. Protocol (summary; the contract is protocol-v1.md)

| Item | Where | Short form |
|---|---|---|
| Offer | down key 10 | `{1: rid, 2: kind (0 withdraw, 1 app, 2 modem), 3: [maj, min, rev, build], 4: size, 5: sha256 (32 B), 6: modem to, 7: modem from, 8: variant, 9: [hw_rev...]}` |
| Download | `GET /device/v1/firmware/<rid>` | `Range: bytes=a-b` (at most 65,536 B), `Authorization: OLv1 <did>.<seq>.<mac>`, mac = HMAC-SHA256(K_dev, "OLv1fw" \|\| did \|\| seq_be32 \|\| CBOR [rid, a, b])[0..16], seq from the uplink frame counter. 206 with `Content-Range` and `Content-Length` |
| Report | up key 10 | `[rid, st, off, why, okb, tries]` in every frame while a job is active, until a final state has been delivered, and in every hello frame |
| Running and pending image | hello keys 10, 11 | `10: [[maj, min, rev, build], confirmed]`, `11: [[maj, min, rev, build], st] / null` (slot 1: 1 upgrade requested, 2 previous or rejected image) |
| Features | hello key 8 | bit 4 OTA application, bit 5 OTA modem delta |
| Events | 17-22 | `ota_offered`, `ota_downloaded`, `ota_installed`, `ota_confirmed`, `ota_reverted`, `ota_failed` |

---

## 6. Server

### 6.1 Release model

Migration `0010_device_ota.sql` (full SQL in protocol-v1.md 5.1):

- `ota_releases`: `id` (the `rid`, never reused), `kind` (1 app, 2 modem delta), app version (`ver_major`, `ver_minor`, `ver_rev`, `ver_build`) and `fwb` (build ID), modem `modem_from` and `modem_to`, `min_from` (lowest running app version allowed to take it), `hw_revs` and `variants` (JSON arrays, NULL = all), `channel` (`beta` or `stable`), `percent` (0-100), `size`, `sha256`, `r2_key`, `keyhash`, `sec_cnt`, `status` (`draft`, `active`, `paused`, `revoked`), `auto_paused`, `notes`, `created`, `created_by`, `activated`, `updated`.
- `device_ota`: one row per device. `channel` (`stable` default, `beta`, `off`), the last report (`rid`, `state`, `off`, `why`, `okb`, `tries`, `reported`), hello image fields (`img_ver`, `img_conf`, `slot2_ver`, `slot2_st`), `offered_rid`, `offered_at`, `failed_rids` (JSON), firmware request counters (`day`, `day_req`, `day_bytes`).
- Files: private R2 bucket (binding `OTA_BUCKET`), key `fw/<rid>/<sha256 hex>.bin`. No public access, no `r2.dev` URL. Only the Worker reads it.

### 6.2 Who gets which offer

On every accepted frame, when `OTA_ENABLED` allows the device (`"beta"`: devices on the beta channel only; `"true"`: all) and the device's channel is not `off`:

1. If the device reports a `rid` in states 1-5 (or 7) and that release is revoked: send a withdraw `{1: rid, 2: 0}`.
2. If it reports state 4 or 5: send nothing.
3. App candidates: `active`, kind 1, channel fits (beta devices take `beta` and `stable`; stable devices only `stable`), in the rollout (`bucket < percent`; beta devices ignore the percent), variant and hw_rev fit, version above the device's running version (hello key 10; unknown version: no app offer), `min_from` at or below it, not in `failed_rids`. Pick the highest version.
4. Modem candidates, only if there is no app candidate and the device has hello feature bit 5: `active`, kind 2, same channel, rollout, variant and hw_rev rules, `modem_from` equal to `devices.modem_fw`, not in `failed_rids`.
5. If the device is already on a job in states 1, 2, 3 or 7 for a release that is still active or paused, and no strictly newer candidate of the same kind exists: send nothing. If a newer one exists: offer it (it supersedes).
6. Otherwise, if a candidate exists and the device's reported `rid` is not that candidate: send the offer, set `offered_rid`, `offered_at`.

Rollout bucket: the first 4 bytes of SHA-256(`"olota1|" + device id`) as a big-endian uint32, modulo 100. Stable per device, so the same devices go first in every rollout (put the owner's devices on `beta`). Example: `a1b2c3d4e5f60718` is bucket 58.

A paused release is not offered to new devices; devices already on it finish. A revoked release is withdrawn from every device that has not confirmed it, its downloads answer 410, and devices on trial revert at their next check-in instead of confirming.

### 6.3 Admin flow (admin.oceanlive.org, owners write, admins read)

1. Create: `POST /admin/ota/releases` (draft).
2. Upload: `PUT /admin/ota/releases/{rid}/image`, raw bytes. For kind 1 the server parses the MCUboot header and TLVs and refuses the file unless: header magic and sizes are consistent with the file length; header version equals the release version; the SHA-256 TLV (0x10) equals the hash of header + image + protected TLVs; the key-hash TLV (0x01) equals SHA-256 of the production public key (`OTA_PUBKEY`); and the ECDSA signature TLV (0x22, DER) verifies with `OTA_PUBKEY` through WebCrypto (ECDSA P-256, SHA-256 over the same bytes; DER converted to raw r||s). App images above 409,600 B are refused (413). Modem deltas: at most 1 MiB, no format check (the modem authenticates them). The file goes to R2; `size`, `sha256`, `keyhash` are stored. With `OTA_PUBKEY` unset every upload is refused (fail closed).
3. Activate: `POST .../activate {percent, channel?}`. Typical ramp: channel `beta` (the owner's devices; percent ignored), then channel `stable` at 10, 50 and 100 %, at least 48 h apart (judgement).
4. Pause / revoke: `POST .../pause`, `POST .../revoke`.
5. Device channel: `POST /admin/devices/ota-channel {id, channel}`.

Every write goes to `admin_log` and counts against `ADMIN_WRITE_LIMIT`. An admin page tab "Firmware" lists releases with per-state device counts and has these buttons.

### 6.4 Blocking a bad release fast

- **Revoke** (one click): no new offers; withdraw at the next check-in for every device that has not confirmed; GET answers 410; trial devices revert instead of confirming. Devices check in at least every 4 h asleep and 15 min awake (defaults), so a revoke reaches the fleet within one upload interval.
- **Auto-pause:** when 2 devices report a revert or a failure (states 7 or 8, or a report with `tries` >= 1) for an active release, the server sets it to `paused` with `auto_paused = 1` and logs `ota_auto_pause`. The owner then revokes or resumes.
- **Master switch:** `OTA_ENABLED = "false"` stops every offer and every download at once (GET answers 404).
- A confirmed bad release cannot be rolled back by MCUboot; publish a fixed release with a higher version.

---

## 7. Data budget

On-air cost per update (judgement, **UNVERIFIED** until test 8): file size x 1.08 + 1 kB. The 8 % covers TCP/IP headers at an MSS of about 1,160 B (1NCE asks for an MTU under about 1,200 B: 40 B per segment, 3.4 %), TCP ACKs from the device (about 1.7 %), TLS record overhead (about 0.2 %), and the request and response headers of each 64 KiB piece (about 0.55 kB each, 0.85 %), with some slack for retransmissions. The 1 kB is 1NCE's per-session rounding. No extra TLS handshake and no DNS lookup: OTA rides the check-in's connection.

| Item | File | On the air |
|---|---|---|
| App update, typical (300 KB image) | 307,200 B | 333 kB |
| App update, largest possible (slot limit) | 409,600 B | 443 kB |
| Modem delta, typical (200 KB, **UNVERIFIED**) | 204,800 B | 222 kB |
| Modem delta, assumed largest (300 KB; Nordic engineer on DevZone: 256 KB on the nRF9160) | 307,200 B | 333 kB |

Device caps (`ol_ota.h`, judgement):

| Cap | Value | Room for |
|---|---|---|
| Per check-in | 120 s of OTA transfer | A whole image on LTE-M (about 100-200 kbit/s: 16-35 s); 2-4 check-ins on NB-IoT (about 25-60 kbit/s) |
| Per UTC day | 1,000 kB and 600 s | Two largest app updates' worth |
| Per calendar year (UTC) | 4,000 kB | 9 largest app updates, or 12 typical ones, or 8 app updates and a modem delta |
| Per release | 2 x size + 64 KiB | One full restart after a hash failure |
| Installs | 1 a day, 2 per release | |

10-year totals against the 500 MB, using the stricter model in `tests/test_data_budget.py` (123 months):

| Case | Routine traffic | OTA | Total | Share |
|---|---|---|---|---|
| Worst case: every month at the governor's 3,000 kB then on the used-up floor (3,486 kB a month), and the OTA cap used in all 11 calendar years the 123 months touch | 428.8 MB | 44.0 MB | **472.8 MB** | 94.6 % |
| Typical: default settings, HTTPS resumed, PSM granted (17.5 MB a year), 2 typical app updates a year and 3 modem deltas in total | 179.4 MB | 7.5 MB | 186.9 MB | 37 % |

- OTA bytes do not count toward the monthly governor, so an update never pushes an owner into data saver.
- Worst single month: 3,486 + 4,000 = 7,486 kB, under 1NCE's suggested 10 MB a month and under the recommended 10 MB per-SIM portal limit (`sim-1nce.md`).
- Downlink of the offer: about 55 B in one reply per release (about 85 B for a modem offer). Report: 13-17 B per frame while a job is active, and in hello frames.
- `tests/test_data_budget.py` gets OTA checks (Section 10): routine worst case plus 11 years of the OTA cap at most 475 MB; the yearly cap holds 2 largest app updates and 1 largest modem delta; the daily cap holds one largest app update; the worst month stays under 10,000 kB.

---

## 8. Energy and car sleep

- Download: only while AWAKE, so the car's DC-DC supplies the radio. The extra radio time is at most 120 s per check-in and 600 s a day.
- Install: one reboot, a 30-60 s swap and one boot check-in from the 12V battery while parked, once per release (twice at most). A check-in costs 1-6 J (design 5.3), so an update costs about the same as one extra asleep upload.
- Nothing in OTA wakes the car: no CAN, no keep-alive, no own check-in, nothing while the car sleeps except the single install right after the car went to sleep with a good battery.
- PROTECT: no download (needs AWAKE), no install (needs PARKED above the floor). A device that enters PROTECT during a job keeps its state and continues after it recovers.

---

## 9. Modem firmware

- **Delta updates: in scope.** The delta goes into the modem's own DFU area (`nrf_modem_delta_dfu_area()`), not into application flash, and the modem verifies Nordic's signature on it. A delta only applies to the exact modem firmware it was made from, so the server targets by the modem string from hello key 3 (`AT+CGMR`).
- Where the owner gets them: nordicsemi.com, nRF9151 product page, Downloads, "nRF91x1 LTE modem firmware". Nordic says delta patches and full binaries are downloadable there. That the release zip contains files named like `mfw_nrf91x1_update_from_<a>_to_<b>.bin` (as nRF9160 zips do) is **UNVERIFIED**. Use only modem versions Nordic lists as certified for the networks the fleet uses (carrier approval, PTCRB), and read the release notes before every rollout.
- **Full modem updates: out.** Nordic: a full modem update needs external flash of at least 4 MB with a Zephyr flash driver, and a major-version jump needs a full update. U15 is 8 MB but is powered only while AWAKE, and a full update through the modem bootloader takes minutes. Without it, the fleet stays on its modem major version (mfw 2.x) for its life. If a major-version update is ever required (security or carrier), the path is an application-driven full update from U15 while AWAKE: download to U15 during awake check-ins (about 2-3 MB, **UNVERIFIED**, about 3 % of a SIM's quota per update), then program the modem from U15 in one awake period with the CAN domain powered and the back-power rule unchanged. That needs its own design. A modem left without firmware after an `INTERNAL_ERROR` or `HARDWARE_ERROR` delta result needs J4 and a programmer.

---

## 10. Work lists

### Firmware (`device/firmware`)

Build and configuration:
1. `sysbuild.conf` (new): `SB_CONFIG_BOOTLOADER_MCUBOOT=y`, `SB_CONFIG_MCUBOOT_MODE_SWAP_USING_MOVE=y`, `SB_CONFIG_BOOT_SIGNATURE_TYPE_ECDSA_P256=y`. No key path in the file.
2. `Kconfig.sysbuild` (new): `config OL_RELEASE` bool. `sysbuild.cmake` (new): the release guard of 3.2 (stop on a missing, relative, `root-*.pem` or MCUboot-module key; compare `imgtool getpub` output with `keys/ota-signing-pub.pem`; require ECDSA P-256 and swap using move; refuse the factory shell). If sysbuild allows a post-build step, also stop when the signed image is above 409,600 B; otherwise that check is in the ops release steps.
3. `sysbuild/mcuboot.conf` (new): `CONFIG_BOOT_WATCHDOG_FEED=y`, `CONFIG_BOOT_VALIDATE_SLOT0=y`, `CONFIG_LOG=n`, `CONFIG_SERIAL=n`, `CONFIG_CONSOLE=n`, `CONFIG_UART_CONSOLE=n`, `CONFIG_MCUBOOT_SERIAL=n`, `CONFIG_MCUBOOT_INDICATION_LED=n`; the two downgrade options only after bench test B4. `sysbuild/mcuboot.overlay` (new): uart0-3, LEDs and buttons disabled, no GPIO use.
4. `keys/ota-signing-pub.pem` (new, public key, added by the owner after generating the key) and `keys/README.md` (what it is; the private key never enters the repo).
5. `pm_static.yml` (new): the table of 2.2. Remove `ncs_add_partition_manager_config(pm_ol.yml)` from `CMakeLists.txt` and delete `pm_ol.yml` once `pm_static.yml` holds `ol_ring` and `ol_nvs`. `BUILD_ASSERT`s in `src/ota.c` on `PM_MCUBOOT_PRIMARY_ADDRESS` 0xC000, `PM_MCUBOOT_SECONDARY_ADDRESS` 0x72000, both sizes 0x66000, `PM_OL_RING_ADDRESS` 0xE0000, `PM_OL_NVS_ADDRESS` 0xF8000 (macro names **UNVERIFIED**), so a drifted layout cannot build.
6. `prj.conf`: `CONFIG_STREAM_FLASH=y`, `CONFIG_STREAM_FLASH_ERASE=y`, `CONFIG_IMG_MANAGER=y`, `CONFIG_MCUBOOT_IMG_MANAGER=y`, `CONFIG_IMG_ERASE_PROGRESSIVELY=y`, `CONFIG_OL_OTA=y`, `CONFIG_OL_OTA_MODEM=y`. No `CONFIG_SETTINGS`, no `FOTA_DOWNLOAD`, `DOWNLOADER` or `DFU_TARGET`. A `release.conf` overlay with `CONFIG_LOG=n`, `CONFIG_SIZE_OPTIMIZATIONS=y`, `CONFIG_ASSERT=n`.
7. `Kconfig`: `OL_OTA` (bool, default y), `OL_OTA_MODEM` (bool, default y, depends on `OL_OTA`).
8. `CMakeLists.txt`: the new sources; a configure-time check that `CONFIG_MCUBOOT_IMGTOOL_SIGN_VERSION` equals `${APP_VERSION_TWEAK_STRING}` (the header version must be the `VERSION` file).
9. `VERSION`: `VERSION_TWEAK` is the release build number and goes up by one for every release. Factory images use `0.0.x`.

Pure logic (`src/logic`, C99, host-tested):
10. `ol_ota.h/.c` (new): `ol_ota_rec_t` (the NVS record of 4.1), `ol_img_ver_t`, `ol_ota_offer_t`, `ol_ota_gate_t` (car state, CAN on, latest mV and whether measured, awake and protect thresholds, Unix time, seconds since the last verified reply, verified reply on this connection, trial flag), reason and state enums, the constants of Section 7 (`OL_OTA_CHUNK 65536`, `OL_OTA_CHECKIN_S 120`, `OL_OTA_DAY_S 600`, `OL_OTA_DAY_KB 1000`, `OL_OTA_YEAR_KB 4000`, `OL_OTA_MAX_TRIES 2`, `OL_OTA_INSTALL_MIN_MV 12200`, `OL_OTA_INSTALL_MARGIN_MV 600`, `OL_OTA_INSTALL_REPLY_S 600`, `OL_OTA_TRIAL_FAILS 3`, `OL_OTA_TRIAL_MAX_S 172800`, `OL_OTA_ERR_CHECKINS 3`, `OL_OTA_BACKOFF_S 86400`, `OL_OTA_IMAGE_MAX 409600`). Functions: `ol_ver_cmp()`, `ol_ota_init()`, `ol_ota_rec_valid()`, `ol_ota_on_offer()`, `ol_ota_may_download()` (returns the byte and time budget for this check-in), `ol_ota_piece_done()`, `ol_ota_download_error()`, `ol_ota_http_status()` (410/416/429 handling), `ol_ota_downloaded()` (hash and size result), `ol_ota_may_install()`, `ol_ota_install_started()`, `ol_ota_on_boot()` (running version, confirmed flag, swap type: TRIAL / FACTORY_CONFIRM / REVERTED / REJECTED / CONFIRMED / NONE), `ol_ota_trial_on_checkin()` (CONFIRM / REVERT(why) / WAIT), `ol_ota_count()` (day and year rollover from Unix time), `ol_ota_report()` and `ol_ota_report_due()`.
11. `ol_sha256.h/.c` (new): SHA-256 with a plain struct state that can be stored in NVS.
12. `ol_mcuboot_hdr.h/.c` (new): parse the 32-byte header (magic, `hdr_size`, `protect_tlv_size`, `img_size`, version).
13. `ol_proto.h/.c`: `OL_LABEL_FW` `"OLv1fw"`; down key 10 into `ol_down_t.has_offer` / `offer` / `offer_bad` (strict shapes; a bad key 10 sets `offer_bad` and is skipped, the reply stays valid); up key 10 (`const ol_ota_report_t *ota` in `ol_up_body_t`); hello keys 10 and 11 (new `ol_hello_t` fields); `ol_fw_auth()` writes the `Authorization` value from did, seq, rid and the range through the existing `ol_mac_fn`.
14. `ol_common.h`: events 17-22, hello feature bits 4 (`OL_FEAT_OTA_APP`) and 5 (`OL_FEAT_OTA_MODEM`).
15. `ol_batch.c`: count the up key 10 bytes in the frame budget.
16. `ol_http.h/.c`: `ol_http_get_head()` (GET with Host, User-Agent, Range, Authorization, optional `Connection: close`); `ol_http_parse_head()` for streamed bodies (status, Content-Length, Content-Range start/end/total, Retry-After, Connection; chunked bodies are an error for 206).

Zephyr glue (`src`):
17. `ota.c` (new) with declarations in `app.h`: `ota_init()` (record, boot facts, factory confirm, events 19/21/22, self-check bookkeeping), `ota_trial()`, `ota_selfcheck_*()`, `ota_on_reply()` (offers, withdraw, trial confirm through `boot_write_img_confirmed()`), `ota_wants_connection()`, `ota_download()` (the GET loop on the open connection: `seq_alloc()` per request, `stream_flash` on `mcuboot_secondary` or the `nrf_modem_delta_dfu_*` calls, NVS after every piece, check-in watchdog fed per piece, OTA bytes measured with `AT%XCONNSTAT`), `ota_after_checkin()` (trial revert decisions, then the install step with `boot_request_upgrade(BOOT_UPGRADE_TEST)`, `nrf_modem_lib_shutdown()`, `sys_reboot(SYS_REBOOT_COLD)`; for the modem `nrf_modem_delta_dfu_update()`, reinit, `NRF_MODEM_LIB_ON_DFU_RES`, `nrf_modem_delta_dfu_rollback()`), `ota_fill_hello()` (running version from `app_version.h`, `boot_is_img_confirmed()`, slot 1 header via `flash_area_read()`), `ota_report()`.
18. `transport.c`: `transport_post()` keeps the connection open when `last` is false (already); new `transport_get_head()` and `transport_read()` for streamed GET bodies, with the existing 30 s socket timeouts and a per-request deadline. Reuse `f_rx` (4 KB); one 4 KB `stream_flash` buffer.
19. `modem.c`: split `modem_init()` into `modem_init()` and `modem_configure()` (system mode, PSM, `AT+CSCON`, `AT%XCONNSTAT`, APN, CA check) so it can run again after a modem update; `modem_fw()` caching `AT+CGMR`; `modem_shutdown()`.
20. `main.c`: load and store `OL_NVS_OTA`; `ota_init()` after `load_state()` and before `modem_init()`; every `store_read()` caller accepts records at least as long as the struct (4.9 rule 2; also for counters, settings, budget, calibration); `measure_fn()` passes `can_fitted = ... && !ota_trial()`; `do_checkin()` sends the last frame without `Connection: close` when `ota_wants_connection()`, calls `ota_download()` after a verified 200, keeps OTA bytes out of `budget_count()`; `apply_reply()` calls `ota_on_reply()`; `checkin_fn()` calls `ota_after_checkin()` after `ol_sched_done()`; `fill_hello()` and `build_frame()` add the OTA fields; feature bits.
21. `README.md`: an "OTA updates" section (what it does and its guarantees, no build or key steps), the new files in "Layout", the new items in "Not verified".

Tests (`tests`, run by `run_tests.py`):
22. `test_ota.c`: offer rules (downgrade, size, blocked, variant, hw_rev, supersede, ignored during INSTALLING/TRIAL, withdraw in each state); download window (each condition of 4.3 alone false); caps (check-in, day, year, release, UTC rollover); 410/416/429 and the 24 h OTA back-off; install window (each condition of 4.5 alone false, floor = max(12,200, cutoff + 600)); boot outcomes (trial, factory confirm, rejected, reverted with retry, failed, confirmed after a lost NVS write); trial confirm and every revert trigger; at most 2 installs per release and 1 a day; report due logic. A 200,000-step random run over car states, voltages, check-in results, resets and offers that asserts: no download unless AWAKE inside a verified check-in; no install unless PARKED, CAN off and above the floor; nothing in PROTECT; CAN never wanted during TRIAL; OTA kB per calendar year at most 4,000; no install of a version at or below the running one.
23. `test_sha256.c`: FIPS 180-4 vectors; the same hash when the input is split at 64-byte boundaries and the state is copied in between.
24. `test_mcuboot_hdr.c`: header parse (good, bad magic, sizes past the file, version fields).
25. `test_proto.c`: the protocol 3.9 OTA vectors byte for byte (offer down frame, withdraw body, report array, hello 10/11, firmware request MAC `53a29bb6...`); a malformed key 10 leaves the rest of the reply applied; frame sizes with key 10 stay within the budget.
26. `test_util.c` (HTTP): `ol_http_get_head()` exact bytes; `ol_http_parse_head()` with Content-Range, missing Content-Length, chunked 206, 416 `bytes */size`.
27. `test_data_budget.py`: OTA constants read from `ol_ota.h`; tests of Section 7 (routine worst case + 11 x 4,000 kB at most 475 MB; yearly cap holds 2 x 443 + 333 kB; daily cap holds 443 kB; worst month under 10,000 kB); `--table` prints the OTA lines.

### Server (`ask-proxy`, uncommitted worktree, behind `DEVICES_ENABLED` and `OTA_ENABLED`)

1. `migrations/0010_device_ota.sql` (new): `ota_releases`, `device_ota`, indexes (protocol 5.1).
2. `wrangler.toml`: `[[r2_buckets]] binding = "OTA_BUCKET"`, `bucket_name = "REPLACE_WITH_YOUR_FIRMWARE_BUCKET"`; vars `OTA_ENABLED = "false"`, `OTA_PUBKEY = ""` with comments.
3. `src/device-ota.ts` (new): `parseOtaReport()`, `parseHelloImage()`, `verCmp()`, `parseVersion("1.2.0+7")`, `rolloutBucket(id)`, `chooseOffer()` (6.2), `offerCbor()`, `otaIngestStatements()` (device_ota upsert from report and hello, `offered_rid`, `failed_rids`, auto-pause with `admin_log`), `firmwareGet()` (protocol 4.4: auth, replay, entitlement, Range, caps, R2 range read into memory, 206 with `Content-Length`), `parseMcubootImage()` and `verifyImage()` (6.3; ECDSA through WebCrypto with DER-to-raw signature conversion), `otaAdmin()` (Section 7 endpoints).
4. `src/device-ingest.ts`: `parseUpBody()` reads up key 10 (6 uints, `st` at most 9) and hello keys 10 and 11 (a bad shape is ignored, never a 400); `frameMac()` takes the label `"fw"`; `ingestFrame()` adds the OTA statements to the batch and down key 10 to the reply when `OTA_ENABLED` allows; `deviceApi()` routes `GET /device/v1/firmware/<rid>`; the header comment updated.
5. `src/devices.ts`: `EVENT_NAMES` 17-22; `DevicesEnv` gets `OTA_ENABLED`, `OTA_PUBKEY`, `OTA_BUCKET`; `DeviceDetail` gets `firmware: { version, confirmed, update: { releaseId, version, state } | null }`; `isDeviceAdminPath()` and `deviceAdmin()` cover `/admin/ota/*` and `/admin/devices/ota-channel` (writes owner-only).
6. `src/admin.ts`: the image upload is a raw body (`application/octet-stream`, at most 1 MiB) and must be read before any JSON parsing; Origin check and write limit as for other writes; header comment lists the new endpoints.
7. `src/index.ts`: `Env` gets `OTA_BUCKET: R2Bucket`.
8. `admin/` page: a "Firmware" tab (release list with per-state counts, create, upload, activate with percent, pause, revoke, device channel).
9. Tests (`test/device-ota.test.ts`, new): offer selection matrix (channel, percent bucket incl. the `a1b2c3d4e5f60718` = 58 vector, variant, hw_rev, `min_from`, version, failed list, modem from-version, app before modem, supersede, nothing during 4/5); the protocol 3.9 offer bytes; withdraw on revoke; nothing when `OTA_ENABLED` is `"false"`, beta-only when `"beta"`; report parsing and bad shapes ignored; hello 10/11 stored; GET: auth vector, 409 replay, 401 bad MAC counted in `mac_fails`, 403 revoked device, 404 when off, 410 not offered and revoked, 400 bad Range and Authorization, 416, 206 bytes and headers, 64 KiB cap, 429 daily caps with `Retry-After`; admin: a synthetic MCUboot image signed in the test with a WebCrypto P-256 key (accepted; wrong key, bad hash TLV, version mismatch, too large, unset `OTA_PUBKEY` refused), activate needs an image, percent ramp, pause keeps in-progress devices, revoke, auto-pause after 2 failures, `admin_log` rows; events 17-22 stored and named in the events API.

---

## 11. Bench tests before the first production MCUboot is flashed

| # | Test | Pass |
|---|---|---|
| B1 | First full release build: image sizes (TF-M, app, signed) | Signed image at most 330 KB, else 2.4 |
| B2 | `boot_is_img_confirmed()` and `mcuboot_swap_type()` for: a factory-flashed image, a test swap, after confirm, after revert | Values as 4.6 assumes |
| B3 | Install on the DK with the hardware watchdog running; pull power at 5 points during the swap | Swap resumes; no watchdog reset during a swap; old or new image always boots |
| B4 | MCUboot `CONFIG_MCUBOOT_DOWNGRADE_PREVENTION_SECURITY_COUNTER` with swap using move in the NCS version for production | Lower counter refused, equal accepted, revert still works. If not: leave it off (3.3) |
| B5 | Scope P0.03 and the CS lines through install, swap, trial and confirm on the first boards | P0.03 low until the first AWAKE power-up after confirm |
| B6 | Revert compatibility: N+1 runs, forced revert, N keeps counters, settings, readings | Same epoch, no 409, no lost readings |
| B7 | Device key after an update that changes TF-M | Verified check-in after the update |
| B8 | Modem delta on the DK: download across a reset, apply, `AT+CGMR`, rollback | All as 4.7; note delta sizes and `nrf_modem_delta_dfu_area()` |
| B9 | Bytes on the air for a 300 KB image on LTE-M and NB-IoT (with test 8) | Within 10 % of Section 7 |

---

## 12. UNVERIFIED

- Every Kconfig symbol and API name here was checked against Nordic's and Zephyr's online docs (sources below), not against a build. Not found in an official page: `CONFIG_MCUBOOT_INDICATION_LED`, `CONFIG_MCUBOOT_SERIAL`, the `PM_*` macro names, the span names in the draft `pm_static.yml`, `APP_TWEAK` in `app_version.h`, `CONFIG_MCUBOOT_EXTRA_IMGTOOL_ARGS`, `CONFIG_MCUBOOT_IMGTOOL_SIGN_VERSION`'s default, `imgtool getpub` options.
- That NCS uses `BOOT_ECDSA_CC310` for MCUboot on the nRF9151 by default; the MCUboot partition fitting 48 KB.
- TF-M size with crypto + ITS on the nRF9151; the application size; the signed image size.
- The swap time (30-60 s), MCUboot's primary validation time.
- That the nRF9151 WDT keeps running across a soft reset (MCUboot feeds it either way).
- `mcuboot_swap_type()` values for a factory-flashed image and after a test swap.
- That a second `boot_request_upgrade(BOOT_UPGRADE_TEST)` after a revert tests the same slot-1 image again.
- MCUboot security-counter downgrade prevention in NCS with swap using move (B4).
- KEYHASH TLV = SHA-256 of the DER SubjectPublicKeyInfo; ECDSA signature TLV in DER over SHA-256 of header + image + protected TLVs; TLV entries as `uint16 type, uint16 len`.
- Modem: delta file names in the nRF91x1 zip, delta sizes, the DFU area size on the nRF9151, `NRF_MODEM_LIB_ON_DFU_RES` behaviour in the NCS version used, CA credentials surviving a delta update, time to apply.
- On-air overhead of 8 %, LTE-M and NB-IoT throughput, 1NCE MTU.
- That Cloudflare keeps the HTTPS connection open after a POST without `Connection: close` long enough for the GETs (the device simply stops if it closes).

---

## Sources

Nordic (checked 2026-11-18):
- Enabling a bootloader chain using sysbuild: https://nrfconnectdocs.nordicsemi.com/ncs/latest/nrf/app_dev/bootloaders_dfu/mcuboot_nsib/bootloader_adding_sysbuild.html
- Essential MCUboot configuration items (modes and signature types with their sysbuild symbols): https://nrfconnectdocs.nordicsemi.com/ncs/latest/nrf/app_dev/bootloaders_dfu/mcuboot_nsib/bootloader_main_config.html
- Downgrade protection: https://nrfconnectdocs.nordicsemi.com/ncs/latest/nrf/app_dev/bootloaders_dfu/mcuboot_nsib/bootloader_downgrade_protection.html
- Configuring partitions on an nRF91 Series device: https://nrfconnectdocs.nordicsemi.com/ncs/latest/nrf/app_dev/device_guides/nrf91/nrf91_dt_partitions.html
- TF-M memory partitioning: https://nrfconnectdocs.nordicsemi.com/ncs/latest/nrf/security/tfm/tfm_partitioning.html
- Partition Manager to devicetree migration: https://nrfconnectdocs.nordicsemi.com/ncs/latest/nrf/releases_and_maturity/migration/migration_partitions.html ; v3.3.0 release notes (Partition Manager deprecated): https://nrfconnectdocs.nordicsemi.com/ncs/latest/nrf/releases_and_maturity/releases/release-notes-3.3.0.html
- DFU target library (progress across reboots needs Settings): https://nrfconnectdocs.nordicsemi.com/ncs/latest/nrf/libraries/dfu/dfu_target.html
- Modem delta DFU: https://nrfconnectdocs.nordicsemi.com/ncs/latest/nrfxlib/nrf_modem/doc/delta_dfu.html
- HTTP full modem update sample (4 MB external flash): https://nrfconnectdocs.nordicsemi.com/ncs/latest/nrf/samples/cellular/http_update/modem_full_update/README.html
- nRF9151 hardware design, internal and external flash: https://docs.nordicsemi.com/r/bundle/nwp_056/page/wp/nwp_054/flash.html
- DevZone, delta size on the nRF9160 and modem major versions: https://devzone.nordicsemi.com/f/nordic-q-a/113316/modem-fota-questions-firmware-compatibility-matrix-and-firmware-file-storage

MCUboot and Zephyr:
- MCUboot design (swap using move, test and revert, header and TLVs, validation, downgrade prevention): https://docs.mcuboot.com/design.html
- MCUboot Zephyr Kconfig (`BOOT_WATCHDOG_FEED`, downgrade options, default key files): https://github.com/mcu-tools/mcuboot/blob/main/boot/zephyr/Kconfig
- Zephyr `dfu/mcuboot.h` (`boot_request_upgrade`, `boot_write_img_confirmed`, `boot_is_img_confirmed`, `mcuboot_swap_type`): https://docs.zephyrproject.org/latest/doxygen/html/mcuboot_8h.html
- Zephyr DFU Kconfig (`IMG_MANAGER`, `MCUBOOT_IMG_MANAGER`, `IMG_ERASE_PROGRESSIVELY`): https://github.com/zephyrproject-rtos/zephyr/blob/main/subsys/dfu/Kconfig

Repo: `device/firmware` (README, `main.c`, `src/logic/ol_sched.c`, `ol_carsm.c`, `ol_http.c`, `ol_proto.c`, `modem.c`, `transport.c`, `can_domain.c`, `nor_flash.c`, `store.c`, `crypto.c`, `pm_ol.yml`, `prj.conf`), `device/protocol-v1.md`, `device/design-v0.1.md`, `device/sim-1nce.md`, `ask-proxy/src/device-ingest.ts`, `devices.ts`, `admin.ts`.
