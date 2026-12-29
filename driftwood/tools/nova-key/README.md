# Driftwood Shell (Nova Install Key, formerly Nova Pico)

A Waveshare RP2040-Zero that installs Driftwood (the launcher, formerly Nova) on an Ocean with Fisker's software
(2.2 / R9.3.7, R9.4.6, or any car without Driftwood), with no phone and no computer.

## How it works

- The key shows up over USB as a phone in file-transfer mode: device class 0 (per interface), one interface with
  class **FF/FF/00** whose interface string is exactly **"MTP"**, bulk IN/OUT (64-byte full-speed packets) and an
  interrupt IN for events. It asks for 100 mA (the RP2040-Zero draws far less), so a port with a small power
  budget still accepts it. It holds one read-only file, `Driftwood Setup.apk`, and never writes anything.
- Only the car's own MTP app (`com.android.mtp`) lists FF/FF/00 in its USB device filter (checked on R9.4.6;
  expected on 2.2 / R9.3.7 until checked there). With a single system app matching, Android starts its
  `ReceiverActivity` directly (it is the default and gets the USB permission), and **Android's Files app opens on the key by itself: no "open with" window**.
- Tapping the file (after copying it to **Manual**) opens Android's own install screen. Driftwood Setup downloads the
  newest public Driftwood (`app-icc-public` from hardware.oceanlive.org), checks its SHA-256 and that it is signed with
  Ocean Live's release key (pinned in the app), and opens the install screen again for Driftwood
  ("Install Driftwood", then "Open Driftwood" in Driftwood Setup).
- **Offline (Setup 1.2):** while the car isn't on the internet, Driftwood Setup shows a Wi-Fi menu: the networks in range, a
  password, Connect. Android asks for the location permission first, without which it lists no networks.
- **Fallback (release 1.02):** if the update API can't be reached or read, Driftwood Setup downloads
  `https://oceanlive.org/latest` instead (it redirects to the newest public Driftwood on hardware.oceanlive.org; https
  only, Ocean Live's hosts only, at most 3 redirects). That link gives no SHA-256, so the pinned release-key check and the
  package name `org.oceanlive.nova` decide alone; anything else is refused. The Setup screen also shows
  "Or download it on any device: oceanlive.org/latest" for a manual download.
- Driftwood itself (8 MB) doesn't fit in the key's 2 MB, and this way a key never goes out of date.
- **Ports:** it has to be the diagnostic USB port in the passenger footwell, a normal full-size USB-A socket (owner, 2026-12-23). The other USB ports don't work
  for the key.

Why it beats a phone: no "charging only" mode, no Android Auto taking the phone over, no lock screen hiding the files.

### Why not still-image class 6/1/1 (the old firmware)

The first firmware used the still-image/PTP class 6/1/1, like a camera. A firmware investigation of the owner's car
(R9.4.6) found two system activities that match 6/1/1: `com.android.mtp/.ReceiverActivity` and the gallery's
`com.android.gallery3d` `IngestActivity`. With two matches Android 8.1 starts SystemUI's `UsbResolverActivity` to
ask which one, but the ICC has no SystemUI, so **nothing happens at all**. A phone in file-transfer mode instead
shows FF/FF/00 named "MTP", which only `com.android.mtp` matches (its `device_filter` lists ff/ff/0 and 6/1/1).
Android's MTP code accepts FF/FF/00 as MTP when the interface name is "MTP" (`MtpNotificationManager.isMtpDevice`,
AOSP `MtpDevice::open`).

Other USB filters on the car, which the key must not match: AutoKit (1314:1520/1521, or device class EF/02) and
the launcher's own (FF/42/01, app `org.oceanlive.nova`).

MS OS 1.0 descriptors (the `MSFT100` string at index 0xEE, then compatible ID `MTP` for interface 0) are sent so
Windows loads its own MTP driver and shows the key as a phone with one file, like an Android phone in file-transfer
mode. Android's host never asks for them, so the car is unaffected. Keys flashed before release 1.01 lack them and
show on Windows as "USB device not recognised" or an unknown device; that doesn't affect the car.

**A key flashed with the old firmware** (camera class 6/1/1, file `Nova Setup.apk`) does nothing on these cars:
re-flash it with `driftwood-shell.uf2` (below).

## Build

```
PICO_SDK_PATH=~/pico-sdk ANDROID_HOME=~/android-sdk \
  NOVA_ICC_STORE_FILE=/path/release.jks NOVA_ICC_KEYINFO=/path/release.json ./build.sh
```
Output: `out/nova-key.uf2`, the same file as `out/driftwood-shell.uf2` (ship this one) and `out/nova-pico.uf2`
(old name), plus `out/NovaSetup.apk`. Without `NOVA_ICC_STORE_FILE` Driftwood Setup is debug-signed (tests only).
`NOVA_ICC_KEYINFO` is a JSON file with `storePassword`, `keyAlias` and `keyPassword`; the release key is not in this repository.
The build ends with `check_uf2.py`, which checks the descriptors, the strings and the APK inside the UF2.

Tests on a PC (from this folder):
```
cc -Ifirmware firmware/mtp_core.c test/test_mtp.c -o t && ./t     # descriptor + MTP protocol
python3 check_uf2.py out/nova-key.uf2 out/NovaSetup.apk           # the built UF2
```

**Only a new Setup?** Keep the firmware that is known to work in cars, and put the new app into that file:
```
python3 swap_app.py <the working driftwood-shell.uf2> out/NovaSetup.apk <the new file>
```
The file on the website is made this way: its firmware is from before release 1.02, which no car has tried yet.

## Flashing a key

Hold **BOOT** on the board, plug it into a computer, let go. A drive called `RPI-RP2` appears: copy
`driftwood-shell.uf2` onto it. The board restarts as the key. About 30 seconds per key.

## Files

| | |
|---|---|
| `firmware/usb_desc.h` | USB names, the string table, the file name and the configuration descriptor (FF/FF/00 "MTP", 100 mA), with the reasons |
| `firmware/mtp_core.c` | MTP responder: device info, one storage, one file, whole and partial reads. Everything else is refused |
| `firmware/main.c` | TinyUSB class driver for it, USB descriptors, the APK built into flash |
| `../../android/setup/` | Driftwood Setup (plain Java, no libraries) |
| `test/test_mtp.c` | checks the descriptor, walks the sequence Android's MTP host uses and parses every reply |
| `check_uf2.py` | checks a built UF2: descriptors, strings, the APK byte for byte |

## Field report: what the ICC accepts (Dec 2026)

A community tester cloned the key on a Heltec WiFi LoRa 32 V4 (ESP32-S3, native USB-C) and tried three USB identities on
their car:

| VID:PID | Interface | Result |
|---|---|---|
| `1209:0001` | still image `06/01/01` (the key before release 1.0) | car powers it, no prompt |
| `04E8:6860` (Samsung), strings "SAMSUNG" / "SAMSUNG_Android" | vendor `FF/FF/00` named "MTP" | works: the ICC opens an MTP session at once |
| `04E8:6860` | `06/01/01` | no prompt |

So the interface type decides it, as `firmware/usb_desc.h` explains: the ICC wants a phone-style `FF/FF/00` "MTP"
interface. Release 1.0 and later already use that interface with our own ID `1209:0001`, and the owner confirmed on
their car (16 Dec 2026) that the key works flawlessly with it. If a car ever ignores it, the next thing to try is
the USB ID, but our released firmware must keep its own ID: borrowing another company's vendor ID is only for a
private test, never for a key we ship.

## Troubleshooting

- **Nothing opens when the key is plugged in:** open the Files app by hand and look for **Driftwood Shell** under the
  drives. If it's listed but won't open (no USB permission was granted because the MTP app didn't start), or it
  isn't there, unplug, wait 5 seconds and plug it in again, in the diagnostic port.
- **An "open with" window, or nothing at all, on a key made before:** it still has the old 6/1/1 firmware: re-flash
  it with `driftwood-shell.uf2` (above).

## Open items

- The FF/FF/00 firmware works on the owner's car (16 Dec 2026, see the field report above). Other cars and software
  versions haven't been reported yet.
- USB IDs are the pid.codes test pair **1209:0001** (kept on purpose; the car matches on the interface class, not
  the IDs). Before selling keys, ask pid.codes (free, open-source hardware) or Raspberry Pi for a PID of our own,
  avoiding AutoKit's 1314:1520/1521.
- **If a car ever shows its own picker instead:** the car also has `CarUsbHandler` (`android.car.usb.handler`). Base
  framework-res leaves `config_UsbDeviceConnectionHandling_component` at `@null`, so the normal filter path above
  applies, but the vendor overlay `framework-res__auto_generated_rro.apk` wasn't fully extracted and could set it.
  If it does, every USB device goes to CarUsbHandler's own picker, whatever the interface class (the old key showing
  nothing at all argues against it). With the key plugged in, record `dumpsys usb` (the handler and the device's
  match) here.
