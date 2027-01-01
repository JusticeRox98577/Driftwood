# ICC simulator lab

The lab pairs the existing ICC simulator with a debug Driftwood build. The same emulator window shows a simulated driver display, the center screen and a climate strip. The cluster is a visual approximation. It displays navigation when Driftwood receives compatible guidance. It does not run QNX or include CoastPlay.

## Run locally

Use the [emulator setup](../README.md) to create and start a disposable Android 8.1 AVD. Use a fresh AVD if the existing app has a different signing key. Set ANDROID_HOME and use the JDK required by the Android project, Python 3.10+ and Bash. From this directory, substitute the serial from adb devices and the actual AVD name.

```sh
export LAB_SERIAL=emulator-5554 LAB_AVD=icc-sim
./build.sh
./install.sh
python3 lab.py
```

Under **Emulator layout** the console shows the whole cockpit, the center screen with the climate strip under it (about as tall as in the car), or the center screen alone. Without the console: `adb shell settings put global ocean_lab_stack 1`, `2` or `0`.

Open http://127.0.0.1:8765/ and choose City loop, Highway, Charge & drive, Trip boundary or Bridge loss. Stop a scenario before changing individual inputs. Use Ctrl+C to close the console. Run python3 -m unittest test_lab to test the host logic.

The build uses the committed driftwood/android tree from HEAD. It applies cockpit.patch and adds the display code inside a disposable checkout. If the patch stops applying after an upstream UI change, update the patch and rerun the build. The simulator app builds from the working tree. Both APKs land in build/. Installation targets the named local emulator only.

## Traces

Use simulated data by default. Recordings in recordings/ are local JSON Lines files. Review them before sharing. To capture an authorized, already forwarded read-only vehicle data stream, supply its loopback port and a new filename while parked.

```sh
mkdir -p recordings
python3 telemetry.py 18899 recordings/example.jsonl --seconds 60
```

The example assumes port 18899 already forwards to the vehicle property service. The capture reads selected numeric properties every two seconds. It omits coordinates, media and identifiers, but speed, odometer and charge data can still be sensitive. Replay targets the simulator. Never expose the console or forwarded ports on a public interface.
