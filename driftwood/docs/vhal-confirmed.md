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
| Driver seat heat | marker, `ICC_DRVRSEATHEATGREQ` (557843836) = 3 low, 2 middle, 1 high, 4 off | 1 and 3 confirmed by the owner 2026-12-24 (Driftwood up to 2.4.0 had them the wrong way round); 4 = off still to check |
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
| Android, right-hand drive | the screen turns the other way round: `user_rotation 3` in landscape (with 1 the picture is upside down, seen on a UK car, 2026-12-24). `ScreenRotation.otherWay`: the driver's "Turn it round", else `ro.hardware.hand_side`, else Driving side |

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

CarInputService logs "HK event" and dispatches an Android KeyEvent to the focused window, but not 284 to 292 while
Fisker's launcher is installed: those all go to Fisker's own input service then, and Driftwood sees none of them:

| Key code | Button |
|---|---|
| 287 / 288 | volume roller under the centre screen, up / down |
| 291 / 292 | left steering scroll wheel, up / down |
| 289 | left scroll wheel press |
| 284, 285, 286 | left steering pad (phone, previous, next); from Fisker's app, not yet seen in a log |
| 290 | right scroll wheel press |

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

### Steering wheel adjust (Car, Controls; "up" seen on a car, the rest from Fisker's own app)

`FISKER_BUS1_ICC_STEERWHLELECADJSWTSTS` (557843749) is a **direction**, not an on/off switch. Fisker's own app
(`SteeringWheelAdjustmentMode`) sends 0 = stop, **1 = up, 2 = down, 3 = out, 4 = in**, and the car keeps moving the
column until it gets the 0. Up to 2.1.1 Driftwood took 1 for "adjust on" and held it: a customer reported that Adjust
moves the wheel all the way up and the scroll wheel does nothing (2026-12-22), which confirms the 1. The other three
are not yet seen on a car.

| Signal | Values Driftwood sends / reads | Notes |
|---|---|---|
| `FISKER_BUS1_ICC_STEERWHLELECADJSWTSTS` (557843749) | 1 to 4 while a button is held (Park only, 8 s at most) or for 1 s after each event of the left scroll wheel; 0 after every move and between two directions, in any gear, ahead of every other write (`VhalBridge.steer`), tried up to 6 times in a row and then until the car took it; once more 2 s later when the move itself got no answer. The developer page and the remote command may send only the 0 | Adjust itself moves nothing. A session ends on Done, after 60 s without use, when the gear leaves Park or can't be read, when the card or Driftwood's screen is left, and after an error |
| `FISKER_BUS1_DSMC_STEERWHLYDIRPOSN` (557842972), `FISKER_BUS1_DSMC_STEERWHLZDIRPOSN` (557842973) | read every second while nothing moves | reach (Y, in/out) and tilt (Z, up/down) positions; logged when they change |
| `FISKER_BUS1_DSMC_STEERWHLYSTS` (557842970), `FISKER_BUS1_DSMC_STEERWHLZSTS` (557842971) | the same | column statuses; codes not mapped yet |
| `FISKER_BUS1_ICC_STEERWHLYDIRDATASYNCNCMD` (557843747), `..._ZDIR...` (557843748) | never sent | memory sync: moves the column to stored positions |

The keys during a session, as in Fisker's own app: 291 / 292 (scroll) up / down, 285 in, 286 out, 289 (scroll wheel
pressed) stop. Driftwood takes them, so they don't change the volume or the track. Only without Fisker's launcher: while
it is installed, the car gives it every one of these keys and Driftwood sees none (the card says so then).

To test (in Park): Car tab, Controls, Steering wheel, Adjust. Nothing may move yet. Hold Up, Down, In and Out a moment
each: the wheel moves that way and stops on letting go. Then, without Fisker's launcher, the scroll wheel and the left
pad. Done: the scroll wheel is the volume again. Settings, Drive check has the "Steering:" lines with every write and
the positions.

### Camping mode (Settings, Camping mode; untested)

NOT yet tried in the car, except the mute, the A/C press, the recirculation press and the ambient brightness (confirmed
above). icc/CampingCar.kt writes them only in Park, saves what the car read before, reads each one back, and writes the
old value back when camping mode ends, in any gear, unless the car reads something else than camping mode's value by then
(someone else changed it: left alone). A mute that is still there more than 10 minutes after the end, or after a new start
of the car, is only undone in Park. The A/C and recirculation presses are only taken back in Park with
`FISKER_BUS1_ECC_MAXFRNTDEFRST` reading 0; otherwise the climate stays as it is. A value that can't be read is never changed.

| Request | Values Driftwood sends | Read back | Notes |
|---|---|---|---|
| `FISKER_BUS1_ICC_ATMLAMPOPENCMD` (557843822) | 0 = off (camping mode only, `VhalBridge.writeAmbientOff`), 1 = on | `FISKER_BUS1_OHC_FCTCRTSTS` (557842827) | Fisker's app sends 1 / 0 for on / off; the 0 was never tried here. If the lamps stay on, brightness 0 is sent instead |
| `FISKER_BUS1_ICC_INTRLAMPTISET` (557843774) | 1 = off, 2 = 15 s, 3 = 30 s, 4 = 45 s, 5 = 1 min (Fisker's encoding); camping mode sends 1 | `FISKER_BUS1_BCM_INTLAMPTISETSTS` (557842899): one lower, 0 = off .. 4 = 1 min | |
| `FISKER_BUS1_ICC_MUTECTRL` (557843778) | 1 = mute, 0 = unmute | `FISKER_BUS1_AMP_MUTECTRLSTS` (557842822), non-zero = muted | absolute, not a toggle |
| `FISKER_BUS1_ICC_CHIMEVOLSET` (557843779) | 0..40; camping mode sends 0 | `FISKER_BUS1_AMP_CHIMEVOLSETSTS` (557842825) | Fisker's app never sends it: the scale is the amplifier's volume scale, a guess |
| `FISKER_BUS1_ICC_ALERTVOLSET` (557843771) | 0..40; camping mode sends 0 | `FISKER_BUS1_AMP_ALERTVOLSETSTS` (557842791) | as above |

Read only: `FISKER_BUS1_OHC_CRTGROUP2FOOTWELL` (557842834), the footwell light's current, before and after the lights go
off; `FISKER_BUS1_ESP_SYSSTS_EPB` (557842881), the parking brake, whose codes are unknown (shown as a number, never
written). Workshop Mode goes through icc/GatedWrites.kt only, in the owner's build.

To test (owner, in Park, awake, a window open): switch on one option at a time, start camping mode, wait a minute, read
its line in Settings, Camping mode, then turn camping mode off and check the car is as before. Settings, Drive check has
the "Camping mode:" lines with every write, its answer and the reading after it.

### Cameras page (Car, "Cameras"; untested)

Driftwood's own page with the car's camera picture (`icc/LiveCamera.kt`), on a car whose bridge has cameras (version 2).
Left and Right ask the car for that view first (`FISKER_BUS2_ICC_VIEWREQ` 2 or 3, always closed with 0), then the bridge
reads the picture. Unlike the Left and Right camera shortcuts it isn't Park only (the owner's decision): any gear but
reverse, opened below 14 km/h, closed above 16 km/h. In reverse the page closes and gives the camera back. It is part of
Driftwood's own screen, so it also shows in the floating window Driftwood uses out of Park.

To check in the car: the "Camera test" button in Park; whether Fisker's own picture appears over the page; what
`FISKER_BUS2_ADASDC_SVS_VIEWSTS` reads for each view; whether the picture stays up from Park to Drive; and, before using it on the move, that the car's own rear camera
comes up as fast as ever when R is selected with the page open.

### Signals the write checks rely on (to be read in the car)

First reading, 21 December 2026, one car, parked, about a minute after the head unit started, screen asleep:
`TBOX_FLSFLG` 0, `VCU_GEARSIGVLD` 1, `VCU_GEARSIG` 1, `ESP_SYSSTS_EPB` 2 (whether the parking brake was on wasn't noted),
`VCU_WRKSHPMODAVLBSTS` 1 (not available). `ICC_WORKSHOPMODE` and `ICC_KL15PWROFFPREVFLAG` themselves can't be read back.
Still to read in Car data (VHAL): awake in Park, and once while driving normally.

| Property | Driftwood takes | If it reads something else |
|---|---|---|
| `FISKER_BUS1_TBOX_FLSFLG` (557847285) | 0 = no software update being flashed | non-zero stops all writes (ordinary ones until it reads 0, or until it is seen with the same value while driving: then it is taken as idle, saved on the car, and forgotten again if it reads 0 on the road); the gated writes need exactly 0. Turning something off (`releases` in GatedWrites.kt, e.g. the side camera view) also goes out while the car's own valid signals show it isn't in Park |
| `FISKER_BUS1_VCU_GEARSIGVLD` (557842841) | 1 = valid | any other value: gear unknown, Park functions are refused |
| `FISKER_BUS1_VCU_GEARSIG` (557842842) | 1 = P | |
| `FISKER_BUS1_ESP_SYSSTS_EPB` (557842881) | nothing yet: its "on" code is needed for Workshop Mode | shown as a number |

### Workshop Mode bench test ("Keep the car on" stays locked until it is done)

Fisker's own feedback lists "park lock disengaged" and "rear axle clutch disengaged" among Workshop Mode's conditions, so
the car may be able to roll while it is on. Driftwood sends nothing for it until `GatedWrites.EPB_APPLIED` and
`GatedWrites.WORKSHOP_BENCH_TESTED` are set (owner's build only). The test, with Fisker's own Workshop Mode switch, on
level ground, wheels chocked on both sides, someone in the driver's seat with a foot on the brake:

1. Read `FISKER_BUS1_ESP_SYSSTS_EPB` with the parking brake on, then off (foot on the brake). Its "on" code is
   `EPB_APPLIED`.
2. Parking brake on, in Park: read `FISKER_BUS1_VCU_WRKSHPMODAVLBSTS` (2 = available) and `FISKER_BUS1_VCU_WRKSHPMODFB`,
   switch Workshop Mode on in Fisker's screen, and read the feedback every few seconds (9 = active).
3. While it is on: does the gear still read P, is the park lock still engaged, does the parking brake hold? Don't go on
   if the car can move.
4. Read the KL15 power-off prevention before, during and after. Does it change by itself when Workshop Mode goes off?
   Whether its value 1 clears it isn't known either; Driftwood never sends 1.
5. Switch it off. How long until the feedback leaves 9, and does the car power down by itself about 10 minutes later?

Only when all of that is written down here: set the two constants, then try "Keep the car on" for a few minutes, awake.
