# Energy dashboard design preview

Download [Energy.html](Energy.html) using GitHub’s **Download raw file** button, then open it locally in a browser. It runs offline with simulated readings. Its preferences and sample trips stay in browser storage. It has no connection to a vehicle.

Try changing the drive state on Now, exploring a route on Range, and editing the electricity price in Trips. On SolarSky, select **Preview sunlight** to compare generation, shade, night, unavailable readings and a roof fault.

![SolarSky design preview with simulated solar output](SolarSky.png)

## Native implementation

The preview shows the intended design. The Android screen currently displays the measurements available through Driftwood and omits unsupported figures. The roof stays still when output is zero or unavailable. The price per kWh comes from the same setting as Trips.

SolarSky uses the same `car_top.webp` as the OV Oops overview. The animation follows the roof's own lines on that picture (`ui/SolarSkyPage.kt`).

The main range is the validated vehicle reading or a labelled head-unit estimate. The separate driving estimate needs 20 miles (32.2 km) of measured driving. It uses the last 20 to 40 measured miles across drives, weighted by distance. Speed comparisons need 10 miles (16.1 km) at that speed over at least two drives. Unconfirmed remaining energy is flagged. Phone arrival charge uses the main range.

### Vehicle checks and open questions

**Tested in a Fisker Ocean on Android 8.1.** With the combined Driftwood 2.9.1-local.7 build, the first visit to Energy showed the previous 60 seconds of pack draw. Leaving and reopening the page preserved the trace. SolarSky displayed live generation in watts. The vehicle reported 92 W during testing.

The original signal comparisons below used Driftwood 2.8.3. The standalone Energy branch also includes subsequent layout refinements to the first frame and tall chart. Those refinements were checked in screenshot tests.

| Signal | Observation | How Energy uses it |
| --- | --- | --- |
| `FISKER_BUS2_BCM_TOTMILG_ODO` | Converted from km and rounded to the mile, it matched the cluster. Both ICC odometer reads failed. | Trips shows the vehicle odometer separately from Driftwood’s recorded distance. |
| `FISKER_BUS1_BMS_PVIU_ENERGYOVERALL` | 292510 Wh gives 292.51 kWh. Stock showed 293 kWh. | Lifetime generation and value at the shared electricity rate. |
| `FISKER_BUS1_BMS_PVIU_ACTPOWER` | 77–78 in sun, then 72 and 92. | Positive values drive the synchronized two-second roof pulse. The owner confirmed 92 W on this Ocean. Display the live value in watts. |

[The SolarSky reader](../../android/app/src/main/java/org/oceanlive/nova/car/EnergySolar.kt) batches the two roof properties every five seconds while SolarSky is visible on the ICC, and every 30 seconds otherwise while the car is awake. [The solar history](../../android/app/src/main/java/org/oceanlive/nova/car/SolarHistory.kt) keeps daily totals and 31 days of hourly averages from them, saved at most every ten minutes, or hourly in the dark. Clear history (Settings, Trips) deletes it. Trips reads the BCM odometer once a minute while visible. Neither reader runs in demo mode. Missing readings show as a dash. An all-zero roof response alone cannot establish that the car has a solar roof.

**Which units and status flags are valid?** Does the same watt scale apply across ICC versions? ACTUALPOWER_STATUS and ENERGYCOUNTERACTUAL_STATUS each returned both 0 and 1. Which values indicate valid readings? The annual and lifetime counters were unchanged across samples about 22 minutes apart. When do they update, and does ACTENGYYEAR count Wh since January 1?

The stock screen showed 931.6 miles added. We have no verified formula for that figure. Daily and yearly figures come only from what Driftwood recorded from the lifetime counter, not from the car’s annual counter. The interactive design preview shows simulated data.

### CoastPlay navigation

Enable notification access for Driftwood’s navigation listener in Driver display and leave direction sharing enabled under CoastPlay → Settings → Navigation. The [CoastPlay v1 fields](https://github.com/JusticeRox98577/Driftwood/pull/22#issuecomment-8096754139) are available starting with beta 26.12.26.0035. Android apps with notification access can also read these fields.

Now and Range show the destination, remaining distance and ETA when supplied. Range also shows the current road. An active Driftwood route takes priority. For a phone route, estimated arrival charge equals current battery percentage multiplied by the fraction of current range left after driving the remaining distance. For example, at 80% with 200 km of range and 50 km to go, the estimate is 60%. A stop is labeled separately when CoastPlay identifies one. The estimate excludes future charging and route elevation. It disappears while rerouting or when inputs are missing.

The receiver keeps only the latest snapshot in memory. It clears on arrival, removal or listener disconnect. By default no destination lookup or parallel routing is performed. If you turn on **Estimate CoastPlay terrain** on Range, Driftwood sends your position and the destination name to its map service for an approximate route, and points along that route to Open-Meteo (api.open-meteo.com) for the weather there. It is off until you turn it on. The receiver has unit tests with sample extras. Live delivery on a Fisker ICC still needs verification.

## Energy history and backups

Settings → Trips → Energy backups and CSV. In Park, choose a dedicated shared folder
such as Documents/Driftwood/Energy. A USB volume also works if Android's document
picker offers it. Automatic backups are off until you choose. Keep the folder private.
Files are unencrypted. Backups include dates, custom trip names, charging locations
you enter, costs and measurements. CSV exports omit place names.

On reinstall, choose Restore backup and select the newest Driftwood-Energy-*.gz first.
Pick the folder again to resume backups. If the latest file fails validation, try the
previous one. Existing records take priority by type and start time. Restore adds
missing settings and solar days. It never restores permissions, GPS traces, live alerts
or an open drive. CSV is for analysis only. Times are Unix milliseconds, costs are
in the same currency units the driver entered, and blank means unavailable.

Finished drives and charges move from trips.json into private SQLite storage in one
transaction. Readable records are imported even if other rows are damaged. When
charges share a start time, the first entry wins. If any records are skipped or the
file is unreadable, Driftwood keeps the original privately until you clear history.
Recording continues even when none of the old records can be read.
Stored sessions retain the original pricing, counters and up to 120 power points.
The live recorder and sharing provider keep the existing 500/200 working windows.
Older sessions load off the main thread on the Trips and Charging pages. Monthly
and annual trends use daily SQL summaries, grouping by local date at ingestion.
Efficiency uses measured distance. Capacity is estimated from qualifying sessions.

The archive also collects hourly solar power, parked observations and wake readings.
Five-minute voltage lows expire after a year of valid readings. The live charts and
12 V warning logic keep their existing rolling windows. A periodic copy of these
rolling stores runs every 30 minutes while recording. A completed drive, charging
session or charge edit also schedules a copy. If enabled, shared backups run after
these events and roughly every six hours while awake. The two latest verified files
created by this installation in the current folder are retained. Previous installations'
files and CSV exports must be removed manually. Clear history removes the private
archive and stops future automatic backups. The independent 12 V guard keeps its
recent safety readings. A storage reset can erase shared storage, so keep a copy off
the car. No history already lost before migration can be recovered.

### Android 8.1 archive test

Build debug with -PnovaMinSdk=26. Run only against a disposable emulator.
The debug test creates a new temporary directory and requires no app installation.

```sh
cd driftwood/android
./gradlew -PnovaMinSdk=26 :app:assembleDebug
adb -e push app/build/outputs/apk/debug/app-debug.apk /data/local/tmp/archive-test.apk
adb -e shell 'CLASSPATH=/data/local/tmp/archive-test.apk app_process /system/bin org.oceanlive.nova.car.ArchiveSmoke /data/local/tmp/archive-test-$$'
```
