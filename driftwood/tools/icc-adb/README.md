# ICC ADB test (Engineering Mode > USB Mode > Device)

Goal: see whether the ICC accepts ADB from a laptop when its USB port is in Device mode, and if so,
collect a read-only snapshot of the system. **The scripts only read; they change nothing.**

## You need
- A laptop with Android **platform-tools** (adb): https://developer.android.com/tools/releases/platform-tools
  (unzip; put `collect.bat` or `collect.sh` in that folder).
- The car's port is **USB-A**. In Device mode the ICC is the device, so the laptop must be the
  host: use a **USB-A male to USB-A male data cable** into a USB-A port on the laptop (or into a
  USB-C-to-A adapter on the laptop). Do **not** use an A-to-C cable into the laptop's USB-C port:
  that cable tells the laptop it is the device, so nothing will connect.
- Before plugging in, check 5 V: in Device mode measure the car port's outer pins (VBUS = pin 1,
  GND = pin 4) with a multimeter.
  - About 0 V: any A-to-A data cable is fine (the laptop supplies the 5 V).
  - About 5 V: use an A-to-A cable with the 5 V wire cut or open (red wire), so the car and the
    laptop don't both push 5 V into each other.

## Steps
1. Engineering Mode > ENGR MENU > USB Mode. Photograph the screen and note what is selected now.
2. Select **Device**. Plug the laptop in.
3. On the laptop: `adb devices`
   - `XXXX device` -> run `collect.bat` (Windows) or `./collect.sh` (Mac/Linux), then see "Before you send it".
     With more than one device in the list (a phone, an emulator), unplug the others or set `ANDROID_SERIAL` first.
   - `XXXX unauthorized` -> look at the car screens for "Allow USB debugging?", tick "Always allow",
     press Allow, run `adb devices` again.
   - Nothing -> Windows: open Device Manager and screenshot anything new (unknown device, "Android",
     MTP, network adapter); right-click it > Properties > Details > Hardware Ids and screenshot that.
     Mac/Linux: run `system_profiler SPUSBDataType` (Mac) or `lsusb -v` (Linux) and save the output.
4. Unplug, set USB Mode back to what it was (it likely resets on restart anyway).

## Before you send it
The scripts take serial numbers, the VIN, MAC addresses, network names, email addresses and coordinates out of the text
files. They can't know everything the car's log holds (a Wi-Fi or Bluetooth name can still be in it), so look through the
folder yourself, `16-logcat.txt` and the screenshot `18-screen.png` above all, and delete what you don't want to share. Then zip it and send it **privately**,
to the person who asked for it. Never attach it to a public issue or post it in a group.

## Don't (yet)
No `adb install`, `adb root`, `adb remount`, `adb reboot bootloader/recovery`, `pm uninstall` or
`pm disable`. Once we've read the snapshot we'll plan the first write together, starting with
installing a harmless test APK.
