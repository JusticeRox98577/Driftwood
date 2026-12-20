# VHAL values confirmed on the owner's car

Values read through the owner's VHAL bridge (127.0.0.1:8899). Only what was seen on the car goes here.

## Bridge command format (bridge started 2026-12-16 03:13)

| Command | Meaning | Seen |
|---|---|---|
| `GETI <id>` / `GETF <id>` | read a global property, no area | `GETI 557842752` -> `OK 1` |
| `SETI <id> <value>` | write a global property, no area | `SETI 557844372 0` -> `OK` |
| `GETG <type> <id>` / `SETG <type> <id> <value>` | typed form; the type letter is required | `GETG 557844999` -> index error (no type) |
| `LIST` | prints every property config to logcat, tag `VHALBRIDGE` | `OK listed 1950 to logcat` |

- `InvocationTargetException` wraps the car's own refusal. Command properties (for example `ICC_LEFRNTWINCTRL`) throw it on read: they are write-only.
- Bytes properties need `GETBY <id>` (not used by Driftwood yet).

## Climate

**Recipe (confirmed 2026-12-16, front defrost):** Fisker's climate buttons are sent as `ICC_ECCSYSSWTCMD = 1`
("climate request") immediately followed by the button property, once; pressing again sends the same pair (toggle).
Correction: the failed shell tests used `SETI <id> 0 <value>` (four words); the bridge reads the third word as the
value, so they all wrote 0. The right form is `SETI <id> <value>` (what Driftwood sends). With it, the shell works too:
front defrost toggles on and off immediately (owner, 2026-12-16). Earlier "nothing happened" results from the shell
(fan, bass, chime, ambient light, charge limit, mirrors, trunk, California mode, windows) need re-testing.

| Button | Sequence | Result |
|---|---|---|
| Front defrost (max) | `ICC_ECCSYSSWTCMD` (557843898) = 1, `ICC_MAXFRNTDEFRSTSET` (557843872) = 1 | toggles defrost (from Driftwood's Set) |
| A/C | marker, `ICC_ACSWTREQ` (557843868) = 1 | works (owner, shell, 3-word form) |
| Recirculation | marker, `ICC_ECCINTEXTCIRCREQ` (557843870) = 1 | works |
| Rear defrost | marker, `ICC_REDEFRSTOPENREQ` (557843809) = 1 | works |
| Steering wheel heat | marker, `ICC_SWH_REQ` (557843842) = 1 | works |
| Driver seat heat | marker, `ICC_DRVRSEATHEATGREQ` (557843836) = level | works |
| AUTO | marker, `ICC_ECCAUTOREQ` (557843866) = 1 | works |
| Fan speed | marker, `ICC_AIRVOLSET` (557843869) = level | works |
| Ambient light brightness | `ICC_SETATMLAMPBRI` (557843819) | untested: ambient light was off |
| Mute | `ICC_MUTECTRL` (557843778) = 1 mute, 0 unmute (no marker needed) | works |

Fisker also re-sends `DRVRTSET` / `REARTSETSYNC` / `AIRVOLSET` / `REARAIRVOLSETSYNC` around climate changes, which is
why a lone temperature or volume write is overwritten within a fraction of a second.

| Property | Values |
|---|---|
| `FISKER_BUS1_ICC_AIRVOLSET` (557843869) | Fan speed. Set works from Driftwood (owner confirmed: 5 = faster, 2 = Fisker's normal). Fisker's own app writes it the same way. |

## Confirmed 2026-12-18 (FiskerHome disabled on the owner's car)

With Fisker's home app disabled nothing re-sends its own values any more, so single writes stick.

### Set temperature

| Write | Result |
|---|---|
| `SETF FISKER_BUS1_ICC_DRVRTSET` (559941015) `22.0`, no marker | `ECC_DRVRTSETSTS` and `ECC_PASSTSETSTS` both read 22.0 within 1 s and stay |

- The starting reading was 32.5 (the car's HI). Driftwood shows a reading of 32.5 or more as HI and 17.5 or less as LO.
- Only 22.0 was written. Driftwood sends 18.0 to 32.0 on the half degree only; the ends 17.5 (LO) and 32.5 (HI) are
  not confirmed as writes and are never sent until they are tested.
- `ICC_PASSTSET` was never written in a test (the passenger reading followed the driver write); Driftwood's passenger
  control uses it within the same 18.0 to 32.0 bound. To confirm in the car.

### Airflow (air outlet) mode

| Write | Result |
|---|---|
| `SETI FISKER_BUS1_ICC_DRVRBLOWMODREQ` (557843899) `v`, no marker | `ECC_DRVRAIROUTLMOD` (557842716) and `ECC_PASSAIROUTLMOD` (557842717) both follow (linked) |

Values: 1 = face, 2 = face and feet, 3 = feet, 4 = feet and windshield, 5 = windshield.
`ICC_PASSBLOWMODREQ` (557843900) is untested and never sent.

### Centre screen rotator

| Step | Write / reading |
|---|---|
| To landscape | `FISKER_BUS1_ICC_CID_TARGET_POSITION` (559941074, float) = `90.0`, then `FISKER_BUS1_ICC_CID_COMMAND_VALID` (557843921) = `1` |
| To portrait | `CID_TARGET_POSITION` = `0.0`, then `CID_COMMAND_VALID` = `1` |
| Position | `FISKER_BUS1_ROTATOR_POS_ROTATOR` (557843081): 1 = portrait, 7 = moving, 2 = landscape |
| Unusable | `ROTATOR_POSSTS` (float) stayed 0.0 |
| Android | `settings put system accelerometer_rotation 0`; `user_rotation 1` in landscape (picture upright), `0` in portrait |

- Driftwood writes only exactly 0.0 or 90.0 to `CID_TARGET_POSITION` and only 1 to `CID_COMMAND_VALID`, in Park only
  (WriteRules enforces both values for every write path).
- `FISKER_BUS1_ICC_CID_POS_LEARN` (screen calibration) and `CID_ROT_SPEED` are never written.

### Media volume (amplifier)

Fisker's launcher hidden on the owner's car, so nothing overrides the write any more.

| Write | Result |
|---|---|
| `SETI FISKER_BUS1_ICC_MAIVOLSET` (557843777, INT) `11`, no marker | `FISKER_BUS1_AMP_MAIVOLSETSTS` (557842824) read 11 within 1 s and stayed (from 10); `10` put it back |

- This is what is heard. Android's `STREAM_MUSIC` (reads 49) does not change the car's volume.
- The car doesn't report a range. Driftwood sends 0 to 40 only (`WriteRules.VOLUME_RANGE`, every write path), one
  step per press or repeat from the last `AMP_MAIVOLSETSTS` reading (or the value it just sent, for 2.5 s), any gear,
  never in Demo (`VhalBridge.writeVolume`, `icc/AmpVolume.kt`). Without the bridge it falls back to Android's volume.
- Mute (`ICC_MUTECTRL`, above) is unchanged.

### Floating buttons backlight

Confirmed in the owner's car (Fisker's launcher hidden): the floating buttons' backlight was off because nothing sent
the level any more (Fisker's launcher used to).

| Write | Result |
|---|---|
| `SETI FISKER_BUS1_ICC_BACKGNDBRILVL` (557843853, INT) `255` | the floating buttons lit up; the owner wants 255 kept |

- The confirmation `FISKER_BUS2_BCM_BACKGNDBRILVL_CFM` (557847396) read 0 whatever was sent: no usable readback.
- Unknown whether the level survives the car's sleep: Driftwood assumes not.
- Driftwood sends it (Settings, Car buttons, "Button lights", on by default at 255; Low/Medium/High/Max = 40/120/200/255):
  once the bridge answers after the service starts, after the bridge was down or the car slept, on every change, and
  every 5 min while awake. Any gear, never in Demo, 0..255 only on every write path (`WriteRules.BACKLIGHT_RANGE`,
  `VhalBridge.writeBacklight`, `icc/ButtonLights.kt`). Off sends nothing (not 0).

### Ambient lighting

Confirmed in the owner's car (Fisker's launcher hidden): the ambient lighting was off because nothing sent it any more
(Fisker's launcher used to).

| Write | Result |
|---|---|
| `SETI FISKER_BUS1_ICC_SETATMLAMPBRI` (557843819, INT) `<b>`, then `SETI FISKER_BUS1_ICC_ATMLAMPOPENCMD` (557843822, INT) `1` | ambient lighting on; `FISKER_BUS1_OHC_FCTCRTSTS` (557842827) reads 1 (0 before), `FISKER_BUS1_OHC_CRTBRI` (557842835) reads the applied brightness |

- The brightness field is 4 bits: 0..15 read back exactly; larger values keep only their low 4 bits (31 -> 15,
  50 -> 2, 100 -> 4). Valid range 0..15; the owner likes 4.
- `GETI` of `ICC_SETATMLAMPBRI` errors (a command): the console's `FCTCRTSTS` / `CRTBRI` are the readback.
- Untested: whether `ATMLAMPOPENCMD` 0 turns it off (likely), and whether it survives the car's sleep (assumed not).
- Driftwood sends it (Settings, Car buttons, "Ambient lighting", on by default at 4, slider 0..15): brightness first,
  then open = 1, once the bridge answers after the service starts, after the bridge was down or the car slept, on
  every change, and every 5 min while awake; each send is confirmed by reading `FCTCRTSTS` = 1 and `CRTBRI` = the
  brightness, and an unconfirmed one is retried after 30 s (4 in a row, then every 5 min). Any gear, never in Demo,
  0..15 only and open = 1 only on every write path (`WriteRules.AMBIENT_BRI_RANGE` / `AMBIENT_OPEN_VALUES`,
  `VhalBridge.writeAmbient`, `icc/AmbientLight.kt`). Off sends nothing (never open 0).

### Hardware keys

CarInputService logs "HK event" and dispatches an Android KeyEvent to the focused window:

| Key code | Button |
|---|---|
| 287 / 288 | volume roller under the centre screen, up / down |
| 291 / 292 | left steering scroll wheel, up / down |
| 289 | left scroll wheel press |
| 290 | right scroll wheel press |

- The left steering pad (inner/outer) did not log as HK; it probably arrives as standard media keys (not yet seen).
- The floating temperature/fan/home buttons send no key events (they are read as properties). `VOLCTRL` never changes;
  volume comes as keys 287/288.
- The right pad (cruise, drive mode) and the right scroll wheel rolling (cruise speed) are the car's own.

## Tested, no effect yet

| Property | What was tried | Result |
|---|---|---|
| `FISKER_BUS1_ICC_MIRRCMD` (557843812) | 1 then 0 | accepted, mirrors don't move |
| `FISKER_BUS1_ICC_TRUNKLOCKCTRL` (557843805) | 1 then 0 | accepted, nothing happens |
| `FISKER_BUS1_ICC_REQCALIFMODHMIBTN` (557843827) | 1 then 0 (shell) | accepted; `TBOX_CALIFORNIA_MODE` (557846539) stays 0 |
| `FISKER_BUS1_ICC_*WINCTRL` (all four) | 0, 1, 2, 99 | accepted, windows never move; WATCH shows no window or ICC events |

Pattern: climate requests act (fan speed sticks; volume/temperature act then Fisker's app restores its value); body-module
requests (windows, mirrors, trunk, California mode) are accepted by the VHAL but ignored by the car.
| `FISKER_BUS1_ICC_MAIVOLSET`, `ICC_DRVRTSET` | volume / temperature | applies for ~0.25 s, then Fisker's app sends its own value back |

2026-12-18: with Fisker's launcher hidden nothing sends its own value back any more, and both writes stick
(`ICC_DRVRTSET`: "Set temperature" above; `ICC_MAIVOLSET`: "Media volume (amplifier)" above).

## Windows

- Setting `ICC_LEFRNTWINCTRL` to 0, 1, 2 or 99 is accepted (`OK`) but nothing moves, and Fisker's own window button logs
  no property write. Next step: the bridge's WATCH command, to see what Fisker sends.


| Property | Values |
|---|---|
| `FISKER_BUS1_BCM_LEFRNTWINSTS` (0x214001fd) | 0 = closed |
| `FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO` (0x21600360, float) | 0 = fully up ... 96.5 = fully down |

The other door windows (RIFRNT, LERE, RIRE) probably use the same scale; not yet checked.

Rear "dog" windows (the small rear quarter glass, California mode), confirmed by the owner:

| Property | Values |
|---|---|
| `FISKER_BUS2_BCM_AP_TL_LEREWINPOSNINFO` (0x21600364, float) | 0 = fully down ... 127.5 = fully up (closed): reversed |
| `FISKER_BUS2_BCM_AP_TL_RIREWINPOSNINFO` (0x21600365, float) | same scale |

`FISKER_BUS2_BCM_AP_RW_WINPOSNINFO` (0x21600366) is then probably the rear (tailgate) glass; not yet checked.

## Candidates, untested (charging and tires)

From the public catalog, NOT yet tried in this car. Driftwood's Settings, Charging and Tires (icc/ChargeTire.kt,
icc/ChargeStartStop.kt) write them only in Park, with exact values (VhalBridge.WriteRules), and check each change
against a status where one is readable: a change the status doesn't follow is written back and shown as "not
confirmed on this car yet". Move a row up to a confirmed section once it has been seen working.

What another owner's CAN captures show (on the CAN bus, not through the VHAL; confirmed on AC while plugged in):

- HV battery power (VCU HVBattActPwr, our `FISKER_BUS1_VCU_HVBATTACTPWR`, kW) is SIGNED: + = into the battery (about
  +5 to +6 kW at 32 A AC, +2 to +3 kW at 16 A); - = out (about -1 to -2 kW when plugged in but stopped). Driftwood
  counts charging as +1.0 kW or more and stopped as below 0.5 kW (negatives included).
- Plug (VCU 0x236): AC fully connected = 2, DC fully connected = 2. Our `FISKER_BUS2_VCU_CHRGGUNSTRT` reads 2 for
  plugged in; 1 and 0 are not plugged in.
- ICC_StopChrgBtn = 1 stops charging within about 1 s; ICC_StartChrgBtn = 1 resumes it about 3 to 4 s later.
- **Confirmed on the owner's car (2026-12-20), on a DC fast charger (~60 kW):** Driftwood's Stop and Start charging buttons both work. On DC, `VCU_CHRGGUNSTRT` reads 0 (it reports the AC gun only); the charge-connection lamp `VCU_CHRGDCHAGUNCNCTNINDCRLAMP` (557843255) reads 1, and that is what Driftwood uses to see the car is plugged in.
- AC current ICC_SetACChrgLmtCrt is a 2-bit code, not amps: 1 = 8 A, 2 = 16 A, 3 = 32 A, 0 = no request; the car
  keeps it.
- Charge limit ICC_SetChrgEndSOC is 0..100 %; the limit the car actually uses reads back on VCU_VehCrtChrgEndSOC. In
  their first test the head unit re-sent its own value every second and the car went back to it within 0.5 s.

| Request (ICC, read_write) | Values Driftwood sends | Status read back | Notes |
|---|---|---|---|
| `FISKER_BUS1_ICC_SETACCHRGLMTCRT` (557843916) | code 1 = 8 A, 2 = 16 A, 3 = 32 A (WriteRules: 1..3 only, never 0), sent once per press | none: `FISKER_BUS2_VCU_ACCHRGCRTUPPRLMT` (557843206) is forbidden-classified (VCU), not read | three buttons, 8 A / 16 A / 32 A. Nothing is written back. While charging, the HV power before and after goes to the Drive log as a hint; otherwise "set (not confirmed on this car yet)". The last choice sent is remembered; an old saved amps value is moved to the nearest code |
| `FISKER_BUS1_ICC_SETCHRGENDSOC` (557843918) | 50..100 in 5 % steps (the signal takes 0..100 %) | `FISKER_BUS2_VCU_VEHCRTCHRGENDSOC` (557847180), the limit the car actually uses | readable; `FISKER_BUS2_VCU_CHRGPWRLIM` (557847438) shown as information. The head unit may put its own value back (see above), so expect "not confirmed" |
| `FISKER_BUS1_ICC_STOPCHRGBTN` (557843913, write-only) | 1 held 1 s, then 0 (once per press; the 0 always) | `FISKER_BUS1_VCU_HVBATTACTPWR` (559944444, FLOAT kW, signed) should drop below 0.5 kW (negative counts); `FISKER_BUS2_VCU_CHRGSTS` (557847179) code should change | the stock screen's Stop button; Charging section and the "Stop charging" quick settings tile (icc/ChargeStartStop.kt). Park only, no confirmation. Watched 15 s; the state codes before/after and `FISKER_BUS2_VCU_CHRGINDCRLAMP` (557843253) go to the Drive log (Settings, Drive check) so the codes can be mapped |
| `FISKER_BUS1_ICC_STARTCHRGBTN` (557843919, write-only) | 1 held 1 s, then 0 (once per confirmed press; the 0 always) | `FISKER_BUS1_VCU_HVBATTACTPWR` should reach +1 kW (about 3 to 4 s after the press) | the stock screen's Start button; asks "Start charging now?". Shown only with the cable (`FISKER_BUS2_VCU_CHRGGUNSTRT`) reading 2 (plugged in) and the power below +1 kW |
| `FISKER_BUS1_ICC_ITPMSRESETSIG` (557843829) | 1 held 1 s, then 0 (once per confirmed press) | `FISKER_BUS1_ESP_TPMS_CALSTS` (557843118), `FISKER_BUS1_ESP_TPMS_CALPREVNSTS` (557843123) | statuses and the warning lamps `ESP_TPMS_WARNLAMPFL/FR/RL/RR` (557843119..557843122) are forbidden-classified (ESP): not read, so the reset always reports "not confirmed" |

To test the charge limit (owner, in Park): read the status in Car data (VHAL), press + once, check the status follows
within 3 s. Charge rate (plugged in on AC, charging): press 16 A, then 32 A, and check the "Charging:" lines in the
Drive log (about +2 to +3 kW at 16 A, +5 to +6 kW at 32 A).
Stop / Start charging (owner, in Park, plugged in): press Stop charging once and watch the charging power for 15 s; then
Settings, Drive check shows the "Charging:" lines with the state codes seen before and after. The 1 s hold is a guess
(the button is write-only, so the stock screen's own press can't be read back): if the car ignores it, try a longer
hold (ChargeStartStop.PRESS_HOLD_MS) before deciding the signal does nothing.
Reading the VCU/ESP statuses would need a read-only exception like `VhalProps.ADAS_VIEW` (owner's decision).

### Steering wheel adjust (Car, Controls; untested)

From the catalog, NOT yet tried in the car. Driftwood's Car tab, Controls, "Steering wheel" card (icc/SteeringAdjust.kt)
shows only when the bridge answers. Adjust is Park only, never in Demo. The assumption: with the head unit's adjust
switch on, the car lets the left steering-wheel scroll wheel / pad move the column, like Fisker's own screen.

| Signal | Values Driftwood sends / reads | Notes |
|---|---|---|
| `FISKER_BUS1_ICC_STEERWHLELECADJSWTSTS` (557843749) | 1 once per tap of Adjust (Park only); 0 at the end, in any gear, tried up to 6 times | assumed 1 = adjust mode on, 0 = off. Ends on Done, after 60 s, when the gear leaves Park or can't be read, when the card or Driftwood's screen is left, and after an error. While on, Driftwood doesn't take keys 291/292/289 (left scroll wheel) or 284/285/286 (left pad) |
| `FISKER_BUS1_DSMC_STEERWHLYDIRPOSN` (557842972), `FISKER_BUS1_DSMC_STEERWHLZDIRPOSN` (557842973) | read every 0.5 s while on | reach (Y, in/out) and tilt (Z, up/down) positions; shown live and logged before/after |
| `FISKER_BUS1_DSMC_STEERWHLYSTS` (557842970), `FISKER_BUS1_DSMC_STEERWHLZSTS` (557842971) | read every 0.5 s while on | column statuses; codes not mapped yet |
| `FISKER_BUS1_ICC_STEERWHLYDIRDATASYNCNCMD` (557843747), `..._ZDIR...` (557843748) | never sent by this feature | memory sync: moves the column to stored positions |

To test (owner, in Park, Fisker's own steering screen closed):
1. Car data (VHAL): note the four DSMC values above.
2. Car tab, Controls, Steering wheel: tap Adjust. The card says "Adjusting: use the left scroll wheel to move the wheel".
3. Roll the left scroll wheel up and down, then press the left pad buttons. Watch the wheel and the reach/tilt numbers.
4. Tap Done. Settings, Drive check: the "Steering:" lines show the positions before and after, every write and its answer.
5. If nothing moved, the card says "(not confirmed on this car yet)". Also try: does the switch need to stay at 1 (it is
   held until Done now), or does the right scroll wheel move it instead? Note what Fisker's own screen does.
6. Check the volume roller still works while adjusting and the left scroll wheel is volume again after Done.
Move the rows up to a confirmed section once seen working, with the value meanings.
