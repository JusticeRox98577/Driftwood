# Energy dashboard design preview

Download [Energy.html](Energy.html) using GitHub’s **Download raw file** button, then open it locally in a browser. It runs offline with simulated readings. Its preferences and sample trips stay in browser storage. It has no connection to a vehicle.

Try changing the drive state on Now, exploring a route on Range, and editing the electricity price in Trips. On SolarSky, select **Preview sunlight** to compare generation, shade, night, unavailable readings and a roof fault.

![SolarSky design preview with simulated solar output](SolarSky.png)

## Native implementation

The preview shows the intended design. The Android screen currently displays the measurements available through Driftwood and omits unsupported figures. The roof stays still when output is zero or unavailable. The price per kWh comes from the same setting as Trips.

### SolarSky bridge handoff for Justice

The Android entry point is [SolarBridge.latest](../../android/app/src/main/java/org/oceanlive/nova/car/EnergySolar.kt). Please publish an immutable SolarReport from the existing reader after confirming the following fields. The emulator catalog initializes these properties to zero, which cannot establish whether a roof is present or producing power.

| Candidate BMS PVIU property | Needed from the bridge |
| --- | --- |
| FISKER_BUS1_BMS_PVIU_ACTPOWER | Confirm scale in watts, invalid values and update interval |
| FISKER_BUS1_BMS_PVIU_ACTUALPOWER_STATUS | Identify valid, unavailable and fault states |
| FISKER_BUS1_BMS_PVIU_ACTENGYYEAR | Confirm annual counter units and rollover date |
| FISKER_BUS1_BMS_PVIU_ENERGYOVERALL | Confirm lifetime scale, precision and reset behavior |
| FISKER_BUS1_BMS_PVIU_ENERGYCOUNTERACTUAL_STATUS | Identify which counter readings are valid |

Supply power in W with the sampling time from Android elapsedRealtime in milliseconds. Live watts expire after 30 seconds. Supply counters in kWh, with the local date of the annual reading in through. Supply date-keyed kWh totals only for measured days, including any known partial total today. Leave unknown values null and unknown dates absent. Publish a fresh empty report on disconnect or vehicle change. Do not infer daily production from annual or lifetime totals.

The native page supports daily history, recorded-period totals, range equivalent and electricity value where inputs allow them. Hourly curves, seasonal insights and fault classifications remain design examples. Range equivalent uses recorded driving efficiency and does not measure a change in battery charge.

### CoastPlay navigation

Enable notification access for Driftwood’s navigation listener in Driver display and leave direction sharing enabled under CoastPlay → Settings → Navigation. The [CoastPlay v1 fields](https://github.com/JusticeRox98577/Driftwood/pull/22#issuecomment-8096754139) are available starting with beta 26.12.26.0035. Android apps with notification access can also read these fields.

Now and Range show the destination, remaining distance and ETA when supplied. Range also shows the current road. An active Driftwood route takes priority. For a phone route, estimated arrival charge equals current battery percentage multiplied by the fraction of current range left after driving the remaining distance. For example, at 80% with 200 km of range and 50 km to go, the estimate is 60%. A stop is labeled separately when CoastPlay identifies one. The estimate excludes future charging and route elevation. It disappears while rerouting or when inputs are missing.

The receiver keeps only the latest snapshot in memory. It clears on arrival, removal or listener disconnect. No destination lookup or parallel routing is performed. The receiver has unit tests with sample extras. Live delivery on a Fisker ICC still needs verification.
