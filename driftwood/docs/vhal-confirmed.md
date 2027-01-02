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
| Rear defrost | on: marker, `ICC_REDEFRSTOPENREQ` (557843809) = 1. Off: the same = 2, alone | both work (owner, 2026-12-27). Not a toggle: another 1 leaves it on. `BCM_REDEFRSTHEATGCMD` (557842914) follows within 0.1 s |
| Steering wheel heat | marker, `ICC_SWH_REQ` (557843842) = 1 | works |
| Driver seat heat | marker, `ICC_DRVRSEATHEATGREQ` (557843836) = 3 low, 2 middle, 1 high, 4 off | 1 and 3 confirmed (Driftwood up to 2.4.0 had them the wrong way round); 4 = off still to check |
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
| Android, right-hand drive | the screen turns the other way round: `user_rotation 3` in landscape (with 1 the picture is upside down, seen on a right-hand-drive car). `ScreenRotation.otherWay`: the driver's "Turn it round", else what the car says (`ro.hardware.hand_side`, or `ro.vehicle.config.Left_hand_or_right_hand_drive` = 1 through ADB; neither read on a car yet), else Driving side |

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
- Mute (`ICC_MUTECTRL`, above): the strip's speaker can send it, in any gear (`VhalBridge.writeMute`, `icc/AmpVolumeMute.kt`);
  the level stays. Until test 2 below went well only the owner's car does (`VhalBridge.mayMute`; `WriteRules.MUTE_CONFIRMED`:
  then set it to true), as the mute may silence the car's chimes too. Every other car gets the level 0, as in every version up to 2.5.2, which
  Fisker's launcher undoes within half a second (it sends its own level all the time, but only reads the mute).
- Unmute goes out from every car, in any gear: speakers on, "louder" and the quick settings slider while they are off.
- `AMP_MUTECTRLSTS` hasn't been looked at in a car. The strip asks for it every 2 s and "louder" before it goes up, so a mute from
  elsewhere (camping mode, Car data) shows as Off. After speakers off or on was sent it counts only once it has said the same: a
  reading that comes late or never changes can't turn the strip round.
- **During a call** the keys and the slider set the call's own level, `SETI FISKER_BUS1_ICC_HFTVOLSET` (0 to 40), read back as
  `FISKER_BUS1_AMP_HFTVOLSETSTS`. Confirmed on one car, 2027-01-01; on in every build since 2.25.0 (AmpVolume.inCall).
- A level the car didn't keep: `AMP_MAIVOLSETSTS`, asked for 1.2 s after the last step, is another one. The strip then says
  "Volume 5: the car didn't keep 4" (`AmpVolume.notKept`). `adb logcat -s CarKeys` and the Media sources check (Developer
  options) have it with the launcher's state, and which player each track button went to.

To test in the car (only 10 and 11 are confirmed):

1. In Park, music on, step from 6 down to 0: every level stays, and 0 is silent.
2. On the owner's car, the strip's speaker: silent at once, the strip says Off. While muted: are the
   indicator, the seat belt chime and the parking sounds still heard? If not, `MUTE_CONFIRMED` stays false. Until it is true,
   "mute" by voice switches the speakers off in Park only and pauses the music on the road (`VoiceActions.mutesSpeakers`).
3. `AMP_MUTECTRLSTS` (557842822) follows: 0, after the tap 1, after the next one 0. The sound comes back with a second tap and
   with "louder". Then mute, lock the car and come back later: is it still muted, and does the strip say so?
4. The volume roller: the number between minus and plus follows each notch.
5. With Fisker's launcher brought back: a step on the strip is undone and the strip says so; mute stays muted.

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

CarInputService logs "HK event" and dispatches an Android KeyEvent to the focused window only, but not 284 to 292 while
Fisker's launcher is installed: those all go to Fisker's own input service then, and Driftwood sees none of them:

| Key code | Button |
|---|---|
| 287 / 288 | volume roller under the centre screen, up / down |
| 291 / 292 | left steering scroll wheel, up / down |
| 289 | left scroll wheel press |
| 284, 285, 286 | left steering pad (phone, previous, next); from Fisker's app, seen as key events in Driftwood |
| 290 | right scroll wheel press |

How a press reaches Driftwood (2.5.2):

- **Driftwood in front** (its pages, its floating window, its dialogs, the 1 x 1 window over AutoKit): the key event itself,
  through the window that has the key focus (`KeyFocus`, `CarButtonsRunner.onKey`).
- **Any other app in front** (Apple Music, a map, the driving lock): until 2.5.1 nowhere, the event went to that app, which knows
  nothing of codes 284 and up. An accessibility key filter doesn't see it either: the car injects these events. Now the
  same press is read from the car's log, which has it whichever app is in front (`CarKeyLog`, `CarKeyLogReader`):

      01-05 10:20:11.672 D/CAR.INPUT( 1000: 2818): HK event received! keycode:287 action:0 repeat:0 flags:0

  (1000: who wrote it, as `-v uid` adds it; not yet seen from the car, the excerpt we have is without. Seen there so far:
  287, 288, 289, 291, 292; the left pad not yet.) Action 0 is down, 1 up; one down and up per notch, 60 to 240 ms apart.
  A quick second notch may come as `repeat:1` after the first one's up. Read live by
  `logcat -v time -v uid -T 1 CAR.INPUT:D *:S`: Driftwood's own process with READ_LOGS, else over the car's ADB on a
  connection of its own. Only while the car's screens are on, only with the service, and not while Fisker's launcher is there.
- A line counts only when its writer's uid is one of the car's own software (the gear's rule, `HeadUnit.makersUid`), it is at
  most 1.5 s old and wasn't read before. A log without uids is not used. Lines end at a newline only (`LogText`): a lone
  carriage return in an app's own message would otherwise begin a made-up line with a made-up writer.
- If Driftwood's own logcat ends at once three times in a row, the car's ADB is tried instead.
- A press that comes both ways acts once (`CarKeyOnce`): same key, same direction, sent within 120 ms. While Driftwood has the
  focus the event counts and the line is dropped. Presses are remembered for 10 s: while Driftwood's page opens, no window has
  the focus and the lines act, and Android then hands the page all the same key events at once.
- **The bridge answers one connection after the other and lets only a few wait.** One too many isn't refused: it is tried again by
  the system a second later. So at most `VhalBridge.PLACES` (3) of Driftwood's are there at once, the volume and the mute go past
  the others, and a connection that takes too long no longer counts as "no bridge" (the volume keys were nobody's until the next
  look then).
- The first notch asks nothing when the strip read the car in the last 3 s; else one question with the level, the mute and the
  update flag (four questions before). `adb logcat -s CarKeys` has the time of the key's line and of "volume +1".
- The volume: at most one bridge write runs and one waits; notches turned faster than that go out together, one step each, at most
  4 per write (`AmpVolume.Roll`).
- Next, previous, play / pause go to the player that plays, else to the one on screen, else to the one that played last, else to the
  newest one (`CarButtons.sessionScore`, `Media.last`). So with a map in front play resumes what pause stopped, not the phone.
- Whose the track keys are depends on what is in front, which the floating buttons' service says. Without it, and with CoastPlay
  installed, Driftwood leaves the track keys alone; Settings says so.
- Over CoastPlay's screen the tracks are Driftwood's while another player of the head unit plays, or loads its next song, and CoastPlay
  doesn't (`Media.besidesCoast`), once CoastPlay has read `/claimed` again. A pause doesn't end that for half an hour, so "play" goes back to
  that player; CoastPlay's own music does. CarPlay's music comes before what Bluetooth says of the phone.
- Fisker's launcher hidden or brought back by anybody (a shell too) is noticed at once (`CarButtonsRunner.launcherWatch`).
- From the log only codes from 284 up: Android and the app in front act on lower ones (media next, volume up) themselves.
- **CoastPlay** on screen, as an app or its drive window: the car hands it the keys, and it leaves alone what `/claimed` lists.
  Until 2.5.1 that was no key at all while CoastPlay had the focus, and Driftwood never saw the press: the volume was left
  to CoastPlay, while what is heard is the amplifier's volume, which goes through the vehicle-data bridge. Now Driftwood
  lists and acts on the volume keys (and any key given a climate, fan or Home action) there too. Next, previous and play /
  pause go to CoastPlay's media session when that says it takes them (from 2.8.7: in one car CoastPlay did nothing with
  them itself while it was on screen); else they stay CoastPlay's, also behind another app while CoastPlay plays and its media session doesn't say it takes them. Nothing
  is listed before this car was seen to write the lines with their writer.

To test in the car (not tried there yet):

1. Settings, Car buttons, "Keys over other apps": the line under it. "On. Press a wheel button now to check it" must turn into
   "Works ..." with the first press, also with Driftwood in front.
2. Apple Music playing in front: roller up and down, the left wheel up, down and pressed, the left pad (is it in the log
   too?). One step per notch, no doubles, no wait. The same over a map and over the driving lock.
3. Driftwood in front: still one step per notch. Press while Apple Music opens and while Driftwood comes back.
4. Phone paused over Bluetooth, Apple Music playing: next and previous go to Apple Music; twice quickly too. With a map in front:
   press the left wheel to pause and again to play: Apple Music goes on, not the phone.
5. CoastPlay in front, as an app and while driving: volume one step per notch; next and previous as CoastPlay did them before.
   Then CarPlay music playing with a map in front: next, previous, play / pause; note which of them do anything.
6. AutoKit in front, with "Keys over AutoKit" on and off (off: Driftwood leaves every key alone there).
7. Fisker's launcher brought back, from Settings and from a shell: Driftwood does nothing with these keys anywhere, at once.
8. Screen off and on again: works within about 3 s. `adb shell ps -A | grep logcat`: none of Driftwood's is left while it is off.
9. `adb logcat -s CarKeys`: "received key 287 (down) from the car's log", then the decision and the action.
10. What it costs: `top` for a few minutes while driving, logd and logcat, with the switch on and off. logcat is woken by every line
    the car logs, also those it leaves out. If `logcat -b main -d -s CAR.INPUT` shows the key lines, `-b main` in
    `CarKeyLog.LOGCAT` spares it the other buffers.
11. Turn the roller as fast as you can, 20 notches: the volume moves 20 steps (or to its end) and stops when you do.
12. Update Driftwood with Apple Music in front: next works there straight away, without changing apps first.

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

- 2027-01-01, one car: the car's owner compared what Driftwood shows for the doors and windows with the car, and it was right.
  `OpenParts.CONFIRMED` is true since. Which tire the car means is a flag of its own, still false.
- Setting `ICC_LEFRNTWINCTRL` to 0, 1, 2 or 99 is accepted (`OK`) but nothing moves, and Fisker's own window button logs
  no property write. Next step: the bridge's WATCH command, to see what Fisker sends.


| Property | Values |
|---|---|
| `FISKER_BUS1_BCM_LEFRNTWINSTS` (0x214001fd) | 0 = closed |
| `FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO` (0x21600360, float) | 0 = fully up ... 96.5 = fully down |

The other door windows (RIFRNT, LERE, RIRE) probably use the same scale; not yet checked.

Rear "dog" windows (the small rear quarter glass, California mode). Cars have **two scales**, both seen:

| Property | One car (the first one read) | Another car (issue 24) |
|---|---|---|
| `FISKER_BUS2_BCM_AP_TL_LEREWINPOSNINFO` (0x21600364), `..._RIREWINPOSNINFO` (0x21600365), float | 127.5 closed ... 0 all the way down | 0 closed ... 92.5 all the way down |
| `FISKER_BUS2_BCM_AP_TL_LEREWINSTS` (557843303), `..._RIREWINSTS` (557843304), int | not read yet | 0 closed, 1 from the first opening until it is shut |

`OpenParts.Scale`: the scale is the one whose closed end the position stands at while the status reads 0; it is kept on the car, and the newest
one counts, but 0 with status 0 only turns a 127.5 car round once its status was seen at 1. Afterwards position and status have to agree, else nothing is said. The first car goes by the 127.5 alone until its status was read.
**To read there:** both statuses closed, half way and all the way down. If they say the same, take `owners` out of `OpenParts`.

`FISKER_BUS2_BCM_AP_RW_WINPOSNINFO` (0x21600366) is the tailgate glass: 0 closed, 98 all the way open, followed the whole way both ways on a car
whose doggy windows go from 0 to 92.5 (2027-01-01). On a car with the other scale it hasn't been looked at.

On the same car the other windows, all doors, the trunk and the roof were compared with their rows, and `FISKER_BUS1_BCM_CENLOCKSWTSTS` (557842937)
went from 1 to 0 as the car was locked and back to 1 as it was unlocked.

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
| `FISKER_BUS1_ICC_SETACCHRGLMTCRT` (557843916) | code 1 = 8 A, 2 = 16 A, 3 = 32 A (WriteRules: 1..3 only, never 0), sent once per press | none: `FISKER_BUS2_VCU_ACCHRGCRTUPPRLMT` (557843206) can be read, but its unit isn't known, so it isn't used | three buttons, 8 A / 16 A / 32 A. Nothing is written back. While charging, the HV power before and after goes to the Drive log as a hint; otherwise "set (not confirmed on this car yet)". The last choice sent is remembered; an old saved amps value is moved to the nearest code |
| `FISKER_BUS1_ICC_SETCHRGENDSOC` (557843918) | 50..100 in 5 % steps (the signal takes 0..100 %) | `FISKER_BUS2_VCU_VEHCRTCHRGENDSOC` (557847180), the limit the car actually uses | readable; `FISKER_BUS2_VCU_CHRGPWRLIM` (557847438) shown as information. The head unit may put its own value back (see above), so expect "not confirmed" |
| `FISKER_BUS1_ICC_STOPCHRGBTN` (557843913, write-only) | 1 held 1 s, then 0 (once per press; the 0 always) | `FISKER_BUS1_VCU_HVBATTACTPWR` (559944444, FLOAT kW, signed) should drop below 0.5 kW (negative counts); `FISKER_BUS2_VCU_CHRGSTS` (557847179) code should change | the stock screen's Stop button; Charging section and the "Stop charging" quick settings tile (icc/ChargeStartStop.kt). Park only, no confirmation. Watched 15 s; the state codes before/after and `FISKER_BUS2_VCU_CHRGINDCRLAMP` (557843253) go to the Drive log (Settings, Drive check) so the codes can be mapped |
| `FISKER_BUS1_ICC_STARTCHRGBTN` (557843919, write-only) | 1 held 1 s, then 0 (once per confirmed press; the 0 always) | `FISKER_BUS1_VCU_HVBATTACTPWR` should reach +1 kW (about 3 to 4 s after the press) | the stock screen's Start button; asks "Start charging now?". Shown only with the cable (`FISKER_BUS2_VCU_CHRGGUNSTRT`) reading 2 (plugged in) and the power below +1 kW |
| `FISKER_BUS1_ICC_ITPMSRESETSIG` (557843829) | 1 held 1 s, then 0 (once per confirmed press) | `FISKER_BUS1_ESP_TPMS_CALSTS` (557843118), `FISKER_BUS1_ESP_TPMS_CALPREVNSTS` (557843123) | both statuses are read before and after the reset and go to the Drive log ("tire reset: calibration status before ... after ..."); their codes aren't known yet. The reset reports "started" when one of them changes within 5 s, else "not confirmed" |

To test the charge limit (owner, in Park): read the status in Car data (VHAL), press + once, check the status follows
within 3 s. Charge rate (plugged in on AC, charging): press 16 A, then 32 A, and check the "Charging:" lines in the
Drive log (about +2 to +3 kW at 16 A, +5 to +6 kW at 32 A).
Stop / Start charging (owner, in Park, plugged in): press Stop charging once and watch the charging power for 15 s; then
Settings, Drive check shows the "Charging:" lines with the state codes seen before and after. The 1 s hold is a guess
(the button is write-only, so the stock screen's own press can't be read back): if the car ignores it, try a longer
hold (ChargeStartStop.PRESS_HOLD_MS) before deciding the signal does nothing.
The VCU and ESP statuses are in the reviewed read-only list (`icc/VhalReviewed.kt`): read, never written.
After a tire reset: note `ESP_TPMS_CALSTS` before, right after, and once it has learned on the road.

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

Measured in a car on 2027-01-01, the positions read 13 times a second: tilt goes 17.4 and reach 14.4 counts a second, the same both ways. The
column takes about 0.33 s to start and hardly runs on. 0.25 s does nothing, 0.35 s one count, 3.19 s 42 counts of reach. A new position is told
every 0.2 to 0.5 s, the last one within 0.51 s after the 0. Full travel is 2 to 82 (tilt) and 2 to 97 (reach) in that car. A status other than 0
shows while the command is on and nothing moves: just before the start, and at the end of the travel.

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

### Side cameras (Car, "Cameras"; to confirm in the car)

The car draws its camera picture itself, above every app: 920 x 512 at x 144, y 576 of the upright screen (x 17 in a
right-hand-drive car), `icc/CameraPlace.kt`. Driftwood asks for a side and builds its page round that place
(`icc/LiveCamera.kt`, `ui/LiveCameraPage.kt`). Any bridge that answers can do it.

| Property | Driftwood sends or reads |
|---|---|
| `FISKER_BUS2_ICC_VIEWREQ` (557844372) | sends 2 = left, 3 = right, 0 = close, nothing else (`icc/GatedWrites.kt`, `icc/SideCamera.kt`) |
| `FISKER_BUS2_ADASDC_SVS_SHOWREQ` (557843458) | reads 1 = a view is being sent |
| `FISKER_BUS2_ADASDC_SVS_VIEWSTS` (557843456) | reads which one: 2 = left, 3 = right |

By hand: any gear but reverse, opened below 14 km/h, closed above 16 km/h (not Park only; for more
see "Side cameras while driving" below). In reverse
the page closes and the view request goes back to 0, as Fisker's own launcher does it. What is open is saved on the car and
closed after a restart of Driftwood. The page also shows in the floating window Driftwood uses out of Park.

Right before a request goes out the gear signal is read once more, when nothing is waited for any more: in reverse, or without
an answer, it doesn't go out. After a close Driftwood reads which view is sent. If it is still the same side after a second, the
0 goes out once more, and after two and a half the page says that the car still shows its camera. If the bridge is gone, the
page says that too and the 0 follows as soon as it answers.

**Test, in Park, about three minutes.** Car standing, someone may look at the screen from the passenger seat.

1. Car, Cameras, Left. Does the picture come, within how many seconds, and does it fill the black place exactly? If a black
   edge stays on one side, note which one and how wide. Is it the left side of the car? Then Right.
2. Close. Is the picture gone at once? Can Close, Left and Right all be touched while a picture is up?
3. "The car isn't sending this camera" instead of a picture: tap Try again once, then run Settings, Developer tools, Camera
   test and send its text.
4. **Reverse check.** Foot on the brake, Left open, select R. The rear camera has to come as fast as without Driftwood, and
   Driftwood's page has to be gone. Back to P: no side picture may come back. Three times, once with Right. If the rear camera
   is ever late or missing: stop here, leave the cameras closed and say so.
5. Left open, select D with the foot on the brake: does the picture stay, with the page round it?
6. A phone call with Left open: the call goes quiet. Close: is it back?
7. Left open, then "Surround view" on the climate display's strip (with Fisker's launcher on the car): the left picture goes, and
   Fisker's surround view comes and stays.

### The X in the car's own camera picture (to confirm in the car)

`icc/CameraCross.kt`. The car opens a view by itself too, with an X at the top right, and leaves the taps to Fisker's launcher.
Where that is gone, or isn't what is on the screen, a place of 150 x 120 px over the X takes them, over every app and Driftwood's own windows, while
`SVS_SHOWREQ` and `SVS_VIEWSTS` say that a view is sent, and the gear is known and isn't reverse. The rear camera's views (4, 7) only once the
gear has not been reverse for a second and a half.

A view the car opened by itself was never asked for: `ICC_VIEWREQ` stands at 0 already, and one more 0 changes nothing. That was
the bug: nobody could close it. Now a tap sends the cancel, `ICC_SVS_CAMVWCNCLREQ` (557846673) = 1, 300 ms later 0, and then `ICC_VIEWREQ` = 0, at any
speed. Selecting reverse in between doesn't leave the 1 standing. A tap on Close sends the same
when the picture is still there. Without a tap Driftwood never sends the cancel. Since 2.23.0 a tap on Close or Back counts as that tap:
seen on one Ocean in Park, the right view stayed up after its 0 had gone out twice. A second after such a close the cancel follows, up to three times, 2 s apart.

**Test, in Park.** 1. Side camera from the Cameras page, then Home with it open: tap the X. 2. Walk up to a parking sensor until
the car opens a view by itself: tap the X. Does the picture go? If not, a line says so after three seconds, and the Drive log has
"the X was tapped, and the car still sends view …". 3. With the picture up select R with the foot on the brake: the rear camera comes as
fast as ever, also right after a tap on the X. 4. Back from R to P or D while the rear camera is still up: tap the X. 5. Next R: the rear camera comes again.

### Automatic brightness (to confirm in the car)

`icc/ScreenLight.kt`. Reads `FISKER_BUS1_BCM_VEHAMBBRI` (557842928, INT, lux) every 3 s, only while Fisker's launcher is gone, and sets
Android's own screen brightness, as the slider does. Nobody has read the sensor on a car yet: Settings, Quick settings shows it. 0 to
25400 count, the sensor's range; more is taken as not read, which changes nothing (what this car sends for "not valid" isn't known). A 0
counts after ten seconds; right after dark screens it takes the screen down to a middle level at once.

The driver display (`icc/DriverDisplaySettings.kt`) goes through the car's setting service for that display and gets two settings only:
33099 = brightness, steps 5 to 10 of 10 (5 is the floor), and 33102 = 0 day, 1 night. Only the owner's car, never while Fisker's
launcher is there. Nobody has seen in a car what they do. The numbers beside them switch warning lights, show test pictures or
reset the display, and are never sent.

**Test.** 1. By day, Settings, Quick settings, Automatic brightness: which lux does it say in the sun, in the shade, in a garage? If
it stays at "Waiting", read 557842928 in Car data. 2. Drive through a tunnel or into a garage: calm, no jumps? 3. Slider up a little:
does it stay there? 4. On the owner's car, in Park: slider from low to high. Does the driver display follow, and are speed, gear and warning
lights as clear as before at its lowest? Does it turn dark at night? Switch Automatic brightness off if anything else changes there.

### Vents once more at the start (to confirm in the car)

`icc/VentsAtStart.kt`, off at first. What `ECC_…MOTACTVSTS` reads is where the climate computer believes the motor to be, not
where the flap is. Each chosen vent that reads open gets 12 on its left-right command, 6 to 15 s to close, then its own two codes again;
400 ms between two vents. Once per start, 12 s after the car is on; never while Fisker's launcher is there. A vent that reads neither shut
nor its old place after the 15 s is still on its way and gets its old place all the same; only one that somebody moved through Driftwood
meanwhile keeps theirs. A chosen vent that isn't read at the start is looked for again every 3 s for a minute and a half, then the others
are done without it.

**Test.** The vent that starts shut: Climate, Vents, "Do it now". Does it close, and does air come out afterwards? Then the
switch on, only that vent, and the next morning again. The Drive log has "Vents (the car started): …".

### Turn signal camera (Settings; to confirm in the car)

**In every build, as a setting that is off at first, and still not confirmed in a car: using it is at your own risk. Its page says
that it is new and what to check. Don't send it by hand.**

`icc/TurnCamera.kt`, the same in every build; `TurnCamera.CONFIRMED` only takes the "New" line away. It reads, five times a second in a
forward gear below 25 km/h with Driftwood on the screen and once a second otherwise:

| Property | Driftwood takes |
|---|---|
| `FISKER_BUS1_BCM_LETRUNLAMPOUTPCMD` (557842917), `BCM_RITRUNLAMPOUTPCMD` (557842918) | not 0 = that lamp is lit (it flashes) |
| `FISKER_BUS1_BCM_DANGERALRMLAMPSWTSTS` (557842913) | not 0 = hazard lights; both lamps lit count as hazard lights too |
| `FISKER_BUS2_ADASDC_SVS_LEFTFLNK3DBTTNSHW` (557847373), `RIGHTFLNK3DBTTNSHW` (557847374) | not used: 1 in Park and 0 in every forward gear on a car that sends the view there all the same |

It opens with one lamp flashing alone, gear signal valid and D, E or S, below 14 km/h for 2 s, no view up,
no phone call, and every reading there for 5 s. It closes above 16 km/h, 2 s after the lamp was last lit, and as soon as one
reading is missing. At most six times a minute, 2 s between two. A view the car doesn't send within 1.5 s is closed and not
asked for again with that signal; after three of them not until the car was parked with its screens off, or the switch was turned
off and on.

In reverse nothing is written: the 0 follows once the car's own valid signal says another gear, and the next request two seconds
after that. One exception: a request that crossed with R (the gear signal reads R right after it) is taken back at once with one 0.

So a view that was up stays asked for (2 or 3) through the whole reverse. **Nobody else clears it when Fisker's launcher is hidden
or removed**: only that launcher writes 0 when the rear camera comes up. Whether the rear camera minds isn't known, so
`TurnCamera.CONFIRMED` stays false until the reverse checks below were done on a car with the launcher as it normally has it. If
the rear camera is ever slower with the request standing, Driftwood has to send one 0 once `VIEWSTS` reads 4 (the rear camera), as
Fisker's launcher does.

**Test, after the one above went well.** Settings, Driving, Turn signal camera: on. The line under the switch says
what the last signal did.

1. In Park, Car data (VHAL): what do 557842917, 557842918 and 557842913 read with the left signal, the right one and the hazard
   lights, and what do 557847373 and 557847374 read? If those two stay 0, the switch can never open anything: send the numbers.
2. In Park, signal left: nothing may open. Then D with the foot on the brake, wait 5 seconds, signal left: the left camera opens.
   Signal off: it closes after about 2 seconds. The same on the right. Hazard lights: nothing.
3. Signal left, tap Close: it stays closed while the signal is on, and opens with the next one.
4. **Reverse check, the first thing to do in any car.** Fisker's launcher as the car normally has it: hidden, if it is hidden. Note
   which. Foot on the brake, signal left in D until the camera is up, then select R with the signal still on: the rear camera comes
   as fast as ever, Driftwood's page is gone, and out of R no side picture stays. Three times on the left, three times on the
   right. If the rear camera is late or missing even once: switch this off and say so. Afterwards Settings, Drive check has the
   lines "side camera: in reverse the car sends view …" (4 is the rear camera): send them.
5. The same once more, but select R in the moment the signal is set, before the camera is up.
6. Walking pace on an empty lot: signal below 14 km/h, then get faster. The picture is gone above 16 km/h.

### Side cameras while driving (Settings, under the switch above; to confirm in the car)

**Not tried in a car, and only in the owner's own build. Building it for a car of your own is at your own risk, above all the
test on the road below. Don't send a view by hand while driving.**

`icc/DrivingCameras.kt` and `icc/DriveGuard.kt`, only in the owner's build (`OwnerPreview.untriedCommands`), off at first, and
turned on in Park only. With it Left and Right by hand and with the turn signal also open and stay at any speed, while the car's
own valid signal reads D, E or S. Every other build keeps 14 / 16 km/h. The same three values are sent (0, 2, 3), nothing else.

**Not known:** the computer that makes the picture also runs the emergency braking. Whether it brakes as quickly with the picture
up, nobody knows, and the guard below can't show it: it sees only what that computer reports. Not known either: whether it closes a
side view by itself at some speed.

Read right before a view is asked for, and with it up at least twice a second:

| Reading (all read only) | At speed the view closes when it |
|---|---|
| `ADAS_HIPRIODEGRADATIONSTS`, `ADAS_LOPRIODEGRADATIONSTS`, `ADAS_SYSFLTWARNREQ`, `ADAS_SYSFLTTYP`, `ADAS_FLTINDCR`, `AEB_REAEB_STS`, `ADAS_FACM_STS`, `ADAS_FACM_TELLTALEREQ`, `ADAS_BSM_ELKA_TELLTALEREQ`, `ADAS_ACCDEGRDREQ`, `ESP_FLTINDCN_ABS`, `ESP_FLTINDCN_EBD` | isn't what it was before, in either direction: nobody knows yet which number is the good one |
| `ADAS_BSDSTS` | goes to off or an error. 0 off, 1 standby, 2 available, 3 active, 4 error: it goes between 1, 2 and 3 all the time in normal driving, so those are nothing |
| `ADAS_AEBWARNSTS`, `ADAS_AEB_RAEB_WARNREQ`, `ADAS_DRVRTAKEOVRREQ` | isn't 0 (that 0 means "no warning" is a guess) |
| the side and rear views' `BTTNSHW`, `SVS_AVAILABLESTS`, `ADAS_LKASTS`, `ADAS_ELKASTS`, `ADAS_ELKA_TELLTALEREQ`, `ADAS_IDS_WARNTXTREQ`, `ADAS_LGTCTRL_STS`, `ADAS_LATCTRL_STS` | never: only written down. The turn signal alone pauses the lane keeping |

- After a change or a warning the switch goes off by itself, with the reason under it, until it is turned on in Park again. A
  reading that is missing twice in a row closes the view too, but leaves the switch on.
- Opened below 14 km/h and one of them is different as the car passes 16 km/h: the view closes and the switch stays. With the
  signal the page says nothing then, and nothing at all after a warning, by hand neither.
- What a view may have changed never counts as "before". Each reading of the first row that is still different when a view closes,
  at any speed, is read again: back within 5 s or at the first look, the switch goes off ("went back once it closed"). Else nothing
  is asked for at speed until it reads as before, or until the switch is turned on in Park again. The line under the switch says so.
- `ADAS_SYSFLTWARNREQ`, `ADAS_SYSFLTTYP`, `ADAS_FLTINDCR`, `ESP_FLTINDCN_ABS` and `ESP_FLTINDCN_EBD` are kept from the moment the
  switch is turned on in Park. While one of them reads something else, nothing is open at speed. It doesn't go on with a camera
  open, or within 3 s of one.
- Nothing is asked for at speed without `AEB_REAEB_STS`, `ADAS_AEBWARNSTS` and one of the fault readings, with a warning on, when
  the side's `BTTNSHW` reads 0, or within 2 s of the last request. To the other side the latest readings count.
- At most 15 s with the signal and 30 s by hand. If the car closes the view, its speed is said, one 0 takes the request back,
  and nothing is asked for again with that signal.
- The car goes on sending a view after its 0: the 0 goes out again every 4 s (after a minute every 30 s) until it stops, not in
  reverse and only with a known gear. The page says so meanwhile, and why the view closed only after that. A tap on Close, or on
  Left or Right when that can't open anything, sends one more, at any speed.
- The bridge stops with a view up: nothing can close it until it answers again. Driftwood doesn't start the bridge by itself on
  the road; a tap on Left or Right does.
- Driftwood is killed with a view up at speed: the 0 goes out once it is back, and the switch is off until Park.
- In reverse only the gear is read, whoever opened the view.
- The adaptive cruise's own state (`ADAS_STS_ACC_ICC`) isn't read: it belongs to the Road view alone.

Settings, Drive check has a line for every view, "driving cameras: left, signal: opened at … closed at … after …", with the reason
and every reading that changed; "after closing" three seconds later for those; "off:" when the switch went off after a close; and
in Park "without a camera", what each reading was on the drive with no view up (while the turn signal's switch is on).

**Test.** The reverse checks of both sections above come first. Two people: the driver only drives, the other one looks at the
screen and writes. Stop, close the camera and turn the switch off if a warning lights up or sounds, if the brakes, the steering or
the cruise feel different, if the picture doesn't go away, or if the rear camera is late or missing. If the picture stays and the
page says that Driftwood can't reach the car, the second person taps Left or Right, or the driver stops.

1. In Park, turn both switches on. If a yellow line says that the car reports a warning or doesn't say how its emergency braking
   is, send the Drive log and stop here.
2. Empty lot, below 14 km/h: signal left, then right, three times each, and once each by hand. The Drive log compares every
   reading with and without the picture: did one change?
3. Another app in front, so that no signal opens a camera: drive ten minutes as always, signalling as always, up to 80 km/h, then
   park. The line "without a camera" says what the readings do anyway.
4. Empty dry road, about 30 km/h: signal left for five seconds, wait ten, then right. Does the picture come, does it stay, is it
   the right side, and is it gone 2 seconds after the signal? Then park and read the Drive log.
5. The same at 50, then at 80 km/h, each only if the one before changed nothing and the switch stayed on.
6. Drive off with the signal on, up to 50 km/h: the picture stays, or it closes at 16 km/h and nothing opens while driving until
   the car was slow again. Settings then says which reading it was. If it is one that step 3 shows changing without a camera too,
   it can be left out of the guard's first row.
7. At 50 km/h once by hand: it closes by itself after 30 seconds. Then, parked, the reverse check once more.

### Stock climate page (to confirm in the car)

**Climate power, SYNC, the rear seats' heat and the rear panel's lock are in every build now, and still not confirmed in a car: using
them is at your own risk. The page says that they are new. Don't send any of them by hand.**

The climate controls of the "Stock" look that Driftwood's other climate screens don't have (`icc/StockClimate.kt`,
`ClimateControl.StockControl` and `VentControl`, `VhalBridge.writeStock` and `writeVent`). The vents are confirmed
(pointed by dragging, closed and opened by a tap). None of the
others has been seen to work in a car. Each one has a constant in `icc/ClimateControl.kt` (`POWER_CONFIRMED`, `SYNC_CONFIRMED`,
`REAR_SEATS_CONFIRMED`, `REAR_LOCK_CONFIRMED`; `AIRBAG_CONFIRMED` for the mark that is only read), false until then. Any gear, never in Demo, only these values, at most 4 writes a second. All INT, global; the names start with
`FISKER_BUS1_`. When a test below went well: set its constant to true and move its row up.

Which car gets one is up to what it reports (`StockClimate.CarHas`, the one place that decides), the same in every build:

| Control | On the screen |
|---|---|
| Climate power, SYNC | from the start; gone once the car has answered three times without that reading |
| Rear left and right seat heat | once its reading is one of 1 to 4 |
| Rear panel lock | once its reading is 0 or 1 |

A reading that came once keeps its key until Driftwood starts again. A car without the rear panel may read 0 there all the time, which is
"locked": then a tap says that the car shows no change, and after the second such tap the key goes, until a 1 was read once.

After each press the reading is looked at every half second, ten times or for six seconds at most (`StockClimate.follow`). Unless it says what was pressed, a
line says "sent, but the car shows no change", or "sent, but the car doesn't say whether it did it".

On the lower screen's strip (Stock look) a tap on a temperature is SYNC and a tap on the fan is climate power; in a car that doesn't report
the one or the other nothing is sent for it, the strip slides to its minus and plus instead, and SYNC isn't drawn. The strip reads both
feedbacks (`ECC_ICCSYSSWTCMDFB`, `ECC_SYNCSTS`) in its own request. It shows OFF while the climate reads off, unless the fan or the A/C
reads on, and the link beside the temperatures while SYNC reads on. The climate page goes by the same rule before it hides the vents
(`StockClimate.off`), as nobody has seen yet what the switch reads. For the same reason every key that switches the climate goes by
the switch and the fan together (`StockClimate.runs`): while the fan blows, a tap sends off. While the switch isn't read, nothing is sent.
A request that gets no answer goes out again without the two, and after the second time in a row they stay out until Driftwood starts again
(a line in the drive log says so), so they never cost the other readings.
To check with tests 1 and 2: that it shows neither at the wrong time.

The front seats aren't new: they go out as on every other climate screen (marker, then the code; the table at the top).
For a seat (all four) nothing is sent while `BCM_APPLIANCECLSLVL` (557842956) reads 3, the car's battery-low level (read
just before each press; not read counts as not low), and for a rear seat also while its level isn't read and none was sent yet. The air direction
ends the front defrost first (`ICC_MAXFRNTDEFRSTSET` = 1, a toggle) only while `ECC_MAXFRNTDEFRST` reads on, and not twice
within 3 s: the reading lags, and a second toggle would switch it on again. SYNC is a toggle too: nothing is sent for it while
`ECC_SYNCSTS` isn't read, nor twice within 3 s; and nothing for the rear panel's lock while it isn't read. A tap says so.

The front seats show the level last sent from Driftwood first, as every other climate screen does, and the car's reading only
before that (`FRONT_SEAT_READING_CONFIRMED` false; true turns it round, once test 3 showed that the reading follows). The rear seats do the same (`REAR_SEATS_CONFIRMED`): with a reading that stays at off, the key still
goes high, middle, low, off, however long between the taps.

| Control | Command | Values | Order | Read back | Meaning |
|---|---|---|---|---|---|
| Climate power | `ICC_ECCSYSSWTCMD` (557843898) | 1 = on, 2 = off | off with the front defrost on: first the front-defrost press, then the 2 | `ECC_ICCSYSSWTCMDFB` (557847245) | 1 = on, any other number = off |
| SYNC | `ICC_DRVRSYNCREQ` (557843867) | 1 = toggle | on: `ICC_ECCSYSSWTCMD` = 1 first; off: the 1 alone | `ECC_SYNCSTS` (557842707) | 1 = on, any other number = off |
| Rear left seat heat | `ICC_REARLESEATHEATGREQ` (557843844) | 4 = off, 3 = low, 2 = middle, 1 = high | alone, no marker | `DSMC_REARLESEATHEATGSTS` (557843011) | same codes |
| Rear right seat heat | `ICC_REARRISEATHEATGREQ` (557843845) | same | alone | `DSMC_REARRISEATHEATGSTS` (557843012) | same codes |
| Rear panel lock | `ICC_REOPERPANLOCKCMD` (557843855) | 0 = lock, 1 = unlock | alone | `RAC_REOPERPANLOCKSTS` (557843025) | 0 = locked, 1 = unlocked, else not known |

The four electric vents, as seen from the seats. Sent once, when the finger lifts: up-down first, then left-right.

| Vent | Up-down | Left-right | Up-down read back | Left-right read back |
|---|---|---|---|---|
| Left | `ICC_LEOUTLUPDWNMOTACTVCMD` (557843713) | `ICC_LEOUTLLERIMOTACTVCMD` (557843714) | `ECC_LEOUTLUPDWNMOTACTVSTS` (557842718) | `ECC_LEOUTLLERIMOTACTVSTS` (557842719) |
| Middle left | `ICC_MIDLEOUTLUPDWNMOTACTVCMD` (557843716) | `ICC_MIDLEOUTLLERIMOTACTVCMD` (557843717) | `ECC_MIDLEOUTLUPDWNMOTACTVSTS` (557842721) | `ECC_MIDLEOUTLLERIMOTACTVSTS` (557842722) |
| Middle right | `ICC_MIDRIOUTLUPDWNMOTACTVCMD` (557843719) | `ICC_MIDRIOUTLLERIMOTACTVCMD` (557843720) | `ECC_MIDRIOUTLUPDWNMOTACTVSTS` (557842724) | `ECC_MIDRIOUTLLERIMOTACTVSTS` (557842725) |
| Right | `ICC_RIOUTLUPDWNMOTACTVCMD` (557843722) | `ICC_RIOUTLLERIMOTACTVCMD` (557843723) | `ECC_RIOUTLUPDWNMOTACTVSTS` (557842727) | `ECC_RIOUTLLERIMOTACTVSTS` (557842728) |

Values, for a place from -100 % (the left or top end) to 100 %: 1 up to -91, 2 up to -71, 3 up to -51, 4 up to -31, 5 up to
-11, 6 (the middle) -10 to 9, 7 from 10, 8 from 30, 9 from 50, 10 from 70, 11 from 90. Closed is 12 on the left-right command
alone; any direction opens the vent again. The readings use the same codes. The `*DAMPRMOTACT*` commands exist; Driftwood
doesn't send them.

#### The rear passengers' panel

`icc/RearPanel.kt` and `icc/RearPanelRunner.kt`, only while Fisker's launcher is gone. The panel tells its presses and shows what the
head unit sends. Without Fisker's launcher it stood at 00 °C and fan 00, and its buttons did nothing.

Seen on one Ocean on December 30, 2026, parked: `ICC_REARTSETSYNC` (559940987) = 24.5 and `ICC_REARAIRVOLSETSYNC` (557843846) = 2
were shown as 24 °C and fan 2, the climate stayed as it was, and both were still there after the panel had been switched off and on.
Every button was read as 1 while pressed (0.2 to 0.5 s for a tap) and 2 from about half a second on: 557843030 / 031 temperature
up / down, 032 / 033 fan up / down, 034 / 035 air left / right, 036 / 037 seat left / right, 027 / 028 volume up / down. The power
button (023) switches the panel itself (024). Its volume is the amplifier's own reading.

Also sent: the seats' picture (557843837, 557843841), °F (`ICC_TEMPUNIT` 557843854 = 1) and the rear air direction
(`ICC_BACKROWAIROUTLMODREQ` 557843896: 1 face, 2 face and feet, 3 feet; read back in 557842702 as 0, 1, 2). The owner of that Ocean
has since tested the panel in the car and reports that it works. A quick tap can still be missed: the car itself passed on only 9 of 20 very
short ones.

Passenger airbag mark, read only: `ACU_PASS_AIRBAG_LED` (557847233). 1 = "off" lit, 2 = "on" lit; everything else (0 neither,
3 both: the start-up check, 4 to 6 not used, 7 invalid) shows nothing, and so does a reading older than 25 s. Until it is
confirmed (`AIRBAG_CONFIRMED`) "unconfirmed" stands beside it in every build but the owner's, whose car it is being compared in.

Tests, in Park, awake, Fisker's launcher removed, Car data (VHAL) open to read, or on the climate page:

1. Power: tap Power on the page: the air stops and 557847245 no longer reads 1.
   Tap it again: air again, reads 1.
2. SYNC: with 557842707 not reading 1, tap SYNC: it reads 1 and the passenger's side follows. Tap it again: it no longer reads 1.
3. Front seats: the levels 1 to 3 went well. Still open: 4 is off, and the reading
   557842999 (passenger 557842976) follows, also after a press on the car's own buttons (then set
   `FRONT_SEAT_READING_CONFIRMED`); and whether 557843836 (557843843) alone, without the marker, does the same.
   Once, with the car's battery low (557842956 reads 3): a tap on a seat says so and sends nothing.
4. Rear seats: tap each through its levels: 557843011 (left) and 557843012 (right) follow with the same codes. A car without them
   reads none of 1 to 4.
5. Rear lock: tap the lock: the rear panel stops answering, 557843025 reads 0. Tap it again: it works again, reads 1.
6. Vents: done from the climate page (557843713 up-down and 557843714 left-right for the left one, and so on). The place the car tells lags behind the motor and is one of 11 steps, so
   the page keeps a knob where the finger left it (`StockClimateLogic.VentPlace`): the reading counts from 9 s after a
   press, and only when it is two steps or more away.
7. Airbag mark: passenger seat empty, then with an adult belted in: 557847233 against the car's own mark.
   One Ocean owner compared the Driftwood passenger airbag mark with the factory indicator
   on December 29, 2026. The displays agreed with the seat empty and with an adult seated.
   This report covers only the two displayed states on one vehicle. It does not establish
   restraint operation, behavior during startup or the mapping on other cars. Keep the
   existing “unconfirmed” label for public builds pending broader verification.
8. Air direction with the front defrost on (`ECC_MAXFRNTDEFRST` reads 1): tap "feet" and at once "face". The defrost
   ends and stays off, the air goes to the face.

Found on the way: **the marker is the power-on command.** `ICC_ECCSYSSWTCMD` = 1 before a press switches the climate on, for
seat and wheel heat too. Its 2 is the "climate off" that `ClimateControl.FanPlan` has been missing.

### Screen sleep time (Settings, Display; to confirm in the car)

**In every build now, and still not confirmed in a car: using it is at your own risk. The setting says that it is new. Don't send it by
hand.**

How long the centre screen stays ready after the driver left the car, in seconds (`icc/ScreenSleep.kt`,
`VhalBridge.writeSleep`, `WriteRules.SLEEP_VALUES`). Read: `FISKER_GET_ENERGY_SAVING_MODE` (557845015, 0x21400a17). Set:
`FISKER_SET_ENERGY_SAVING_MODE` (557845016, 0x21400a18). Both INT, global. Only these are ever sent: 10, 30, 60, 120, 300, 600,
900, 1800, 3600, 7200, 14400, 28800, 43200, 86400. Park only, never in Demo, once per change and only after the car's own number
was read; then read back for up to 4 s, and a line says whether the car took it. `ScreenSleep.CONFIRMED` only takes the "New" line away
once the test below went well.

Fisker's launcher reads the same number and knows three: 30, 7200 and 86400 (1.1.51, software 2.5 and 2.6), or 10, 1800 and 86400
(1.1.49 and before, software 2.2). At any other it may stop with an error. So while it is installed and not hidden only its
own are offered, beside the number the car has (its version isn't known: 86400 alone, which all of them have), and "Bring
back Fisker's launcher" first sets one of them, waits until it reads back, and otherwise leaves the launcher hidden. The
launcher can also come back without that button. After a Fisker update, or `pm unhide` over ADB, Driftwood finds it at its next
start and sets one of its times once, in Park (`ScreenSleep.launcherSeen`); until then the launcher may stop. After a factory
reset Driftwood is gone and nothing puts it right. A number that Driftwood never set, and can't have set, is left alone; and where
the number the car has isn't one it took from Driftwood in this install, the launcher comes back even if the car doesn't take the time.

**Before a factory reset or a Fisker update, choose 30 s, 2 h or 24 h** (10 s, 30 min or 24 h on software 2.2), and read it back.

Test, in Park, awake, in this order. Fisker's launcher hidden, Car data (VHAL) open. From step 2 on the car has a time that Fisker's
launcher may not know: no factory reset and no Fisker update until step 5 is done.

1. Read 557845015 and note it. It should be one of Fisker's three (which one did Fisker's settings show before?).
2. In Settings, Display, Screen sleep time: one step up or down, to a time that isn't Fisker's (7200 to 3600). Does 557845015
   follow, and how fast? Does the line under the pill say so? If it stays as it was: does it take 30 or 86400?
3. Set 1 min. Leave and lock the car, keep the key away. After how long does the centre screen go off, and is it gone after
   about a minute more? Then 5 min and once more. Is the number still there after the car slept, and after a restart of the screen?
4. Back to 30 s, 2 h or 24 h by hand, read it back, and only then bring Fisker's launcher back: does its own setting show that
   time? Hide it, set 5 min, and press "Bring back Fisker's launcher": 557845015 has to read one of the three before it shows.
5. 24 h, overnight: the 12 V battery's voltage in the evening and in the morning, against a night with 30 s. Then leave it at 30 s,
   2 h or 24 h.

If a step goes wrong: choose 30 s (or the number noted in step 1) on the page, and read it back.

### Climate and volume by voice (to try in the car)

No new signal: a spoken command (`voice/ClimateWords.kt`) goes out through the same writes as a tap on the climate page
(`voice/ClimateByVoice.kt`: `writeClimate`, `writeTemp`, `writeVent`, `writeVolume`, `writeMute`), once per command, in any
gear, never in Demo. The climate is read in one batch right before it: a key that switches back and forth (A/C, AUTO,
recirculation, both defrosts, wheel heat) is pressed only when its state was read and is the other one; "warmer", "cooler", "fan
up" and "fan down" need the reading they start from. Temperatures 18 to 32 °C on the half degree (64 to 90 °F), fan 1 to 7, volume
0 to 25. "Climate off" and "climate on" (`ICC_ECCSYSSWTCMD` 2 and 1, above) only in a car that reports its climate's switch, and only
said to be done once it reads so.
The rear seats, locks, windows and the rest are refused.

**Not seen yet: where "point the vents at me" really points.** The places are worked out from where the vents sit in the dash: each
of the driver's two vents turned 60 % towards the seat and 40 % up (`ClimatePlan.AT_X`, `AT_Y`), codes 9 and 3 left-right, 4 up-down.
"Away from me" is 80 % to the window, 20 % between the seats, and 80 % up.

To try, in Park, voice on, the climate page open beside it, one after the other and each time a look at the page:

1. "Set it to 70", "set it to 21", "warmer", "two degrees cooler": the page shows what was said.
2. "Fan to three", "fan up", "more air", "fan off" (it says that one is the lowest, and sends nothing).
3. "A/C on" twice: the second time it says that it is on already and the page doesn't change. The same with "defrost the front",
   "rear defrost on", "climate on auto", "recirculation on", "heat the steering wheel", then each with "off".
4. "Warm up my seat", "seat heat to low", "turn off my seat heat"; "warm up the passenger seat".
5. "Air to my face", "point the vents at me": does the air meet your face? If not, drag the two fans until it does, read their places
   (557842718, 557842719, 557842721, 557842722) and put them into `AT_X` and `AT_Y`. Then "point the vents at the passenger", "center the
   vents", "close the vents", "open the vents".
6. Music on: "volume ten", "volume 30" (refused), "mute", "unmute", "louder" while muted. Test 2 of the media volume above (what is still heard
   while muted) goes for "mute" too.
7. With the copilot on, on the road, a passenger beside you: "set it to 70" and "turn off the A/C" are done at once, and "why is my range lower
   today" still goes to the copilot.

### Warm me up, Clear the windows, and each driver's own climate (to try in the car)

No new signal: all of it goes out through the writes above, from every build. What hasn't been seen on a car is how the car takes them together.

**Warm me up / Clear the windows** (`icc/ClimateProgram.kt`, `icc/ClimatePrograms.kt`): ten minutes, any gear, never in Demo, nothing when the
fan or a temperature isn't read.

| Program | Sends, once each and only what reads otherwise | Goes back |
|---|---|---|
| Warm me up | AUTO off, wheel heat on, fan 5, air 2, `ICC_DRVRTSET` and `ICC_PASSTSET` 28.0, driver seat level 3 (not while the battery is low, or automatic seat heat runs). AUTO, fan and air only when the front defrost reads off | all of it, AUTO last; the seat also when it can't be read |
| Clear the windows | front defrost first; then, once `ECC_MAXFRNTDEFRST` reads on and the climate was read again: rear defrost on, A/C on, recirculation off | front defrost first; read again; then the rest, and the fan, air, AUTO and temperatures the car may have changed along with the defrost |

- Only what still stands where the program put it goes back; what the driver changed stays. A fan that was off comes back as 1.
- While the climate is off (`ECC_ICCSYSSWTCMDFB` not 1 and the fan 0) nothing goes back, as the marker would switch it on: it waits until it is
  on. The climate from before is kept over a restart of Driftwood and of the screen. Asked for again while it only waits, the program starts anew and
  that climate stays the one to come back to.

**A driver's own climate** (`icc/CarProfiles.kt`) now also keeps `ICC_DRVRTSET`, `ICC_PASSTSET`, `ICC_DRVRBLOWMODREQ` and the four vents, each sent only when the
car reads another value: the keys, both temperatures, fan, air, seats, then the vents one after the other, 400 ms apart. AUTO, A/C, recirculation, fan and air
aren't sent unless the front defrost reads off. A program or MAX A/C that runs, or still has to give the climate back, ends first; then 4 s for the car to follow.
With a phone or a key chosen (`profile/WhoDrives.kt`), it goes out by itself once per car start, before the car moves: only when Driftwood's first window comes
within 2 minutes of the start, not a second time after a crash, and after climate AUTO and the FiPilot page if they are set for the start. The key is
`PKC_USERPROFILEID`, read only. Only a 1 was ever read, so until test 10 (`CarProfiles.KEY_CONFIRMED`) a key is marked "unconfirmed" where one is chosen, and
it says who drives only for the driver it was chosen for.
By itself (`icc/OwnClimate.kt`) nothing goes out while the front defrost reads on or isn't read, while MAX A/C or a program runs, once anybody set the climate since
the start, and while the climate is off (it waits up to a minute for it). After a dark screen only when the car had been left: the climate read off, the
driver's door was open, or the head unit itself had slept.

To try, in Park, the climate page open:

1. Recirculation on, both defrosts off, AUTO on, 21 degrees. "Clear the windows": both defrosts on, A/C on, recirculation off. Note what the car itself did to
   the fan, the air, the A/C and AUTO when the front defrost came on. Tap again: all as before, AUTO too?
2. "Warm me up", lower the driver's temperature by hand, tap again: that temperature stays, the rest goes back. Did the seat go off again (code 4)?
3. "Warm me up", then leave and lock the car after five minutes. At the next start: is the climate the old one within a minute?
4. MAX A/C on, then "Warm me up", then end it: is it the climate from before MAX A/C?
5. Two drivers with two temperatures and other vents, each saved with "Save now". Choose the phones, restart the screen with only one phone's Bluetooth on: that
   driver's look and climate come by themselves, the line names them. Then the other one's, then both phones: it asks.
6. With wireless CarPlay: does the phone still connect over Bluetooth first, long enough to be seen (it is looked at every 2 s)?
7. The passenger's 72 and the driver's 68 saved, SYNC on: after "Use mine", do both sides read what was saved?
8. A climate saved with recirculation on and fan 2. Leave the car, come back, tap "Clear the windows" before the phone connects: the line names the driver and the
   windows go on clearing. "Use mine" now: only the temperatures, seats and vents change.
9. At a charger, in Park: set 24 degrees by hand, let the screen go dark for three minutes, wake it: the line may name the driver, the climate stays. Then a night
   at home: does the saved climate come in the morning? If not, what do `ECC_ICCSYSSWTCMDFB` and the fan read in the first seconds?
10. Settings, Profiles, Choose beside a name, with only key A in the car, then with only key B: "Key 1", or two numbers? Two numbers both times the same way round:
    `CarProfiles.KEY_CONFIRMED` to true.
11. "Set climate to Auto at start" on and a climate saved with AUTO off, Fisker's launcher there: after a car start, is it the saved one in the end?

### Charging in the cheap hours (to try in the car)

**In every build now, and still not confirmed in a car: using it is at your own risk, so look in the morning whether the car is charged.
Its page says that it is new. Don't send it by hand.**

Battery and car, "Charge in the cheap hours", and Settings, Charging (`icc/OffPeak.kt`, `VhalBridge.writeOffPeak`): in Park, never in
Demo. One send for a change (a few quick taps on the hours go out as
one, 1.5 s after the last), in this order:

| Property | Value |
|---|---|
| `FISKER_BUS1_ICC_SCHEDULECHARG_START_HR` (557847188), `_START_MINS` (557847186) | 0 to 23, 0 to 59: the charge may start |
| `FISKER_BUS1_ICC_SCHEDULECHARG_END_HR` (557847187), `_END_MINS` (557847185) | the same: it has to be over |
| `FISKER_BUS2_ICC_RESVACCHRGSTRTSET` (557844327) | then 1 = keep to them; switched off only this one goes out: 2 |

The car keeps one window, every day the same. The driver may want more: several a day, others at the weekend, or the cheapest hours of
the plan (`car/Tariff.kt`). So the car gets the one that applies next (`OffPeak.next`: windows that touch, over midnight too, are
one), and another when that changes. The driver's own change goes out at once; by itself (`OffPeakRunner.look`, from the trip recorder's
loop, which runs anyway) only when all of this is true: the schedule is on, the next window is another than the car has, the gear is P, it isn't Demo, and the
charging power is known and is none. Each window goes out once: one that fails is shown as not sent and waits for "Send again", and
only the window after it is tried again. The same five properties and the same checks; nothing wakes the car or the screen or keeps them awake.

Why not at the minute a window ends: a charge may still run then. The car is meant to stop it by the window it has. Were the next window sent
in that moment, the car would be outside its hours and might cut the charge, or, with the two windows swapped under it, start
anew. Waiting for no power costs nothing, as there is no charge in the gap, and it also spares a charge that was started by hand, one
on a fast charger, and one that runs by an old window after the screen slept. If the car doesn't stop at the end of its window,
nothing is sent and the page says so; the driver can still change the hours or tap Stop charging.

What this can't do: while the screen sleeps nothing is sent, so the car keeps to the window it got last, also on a day it isn't meant for, and a
second window of that day is missed. The page says it in one line. A window longer than 23 h 45 min (a whole weekend) can't be said
with one start and one end: a quarter of an hour a day is left out, before it begins after its start, later after its end.

No reading says what the car keeps. The page says "sent to the car" and goes by the charging power: plugged in on AC (cable 2)
outside the hours and no power is "Starts at …", power there is "The car started anyway", unless Start charging was tapped;
no power from ten minutes into the hours on is "Plugged in, but not charging in these hours". While
`VCU_CHRGSTS` says finished (4) or error (5, "Charging in plain words" below) that is said instead.

To try, at home on AC:

1. Compare "Car clock" in Car data (VHAL) with the real time: the car goes by its own.
2. Plugged in and charging, in Park: start 15 minutes ahead (the next quarter), end an hour after it, switch on. Does it stop charging, and
   when? Does it start by itself at the quarter?
3. While it waits: what does `VCU_CHRGSTS` say (1?), and does Battery say "Plugged in, starts at …"? Then tap Start charging: does it
   start at once? Then unplug and plug in again: does it wait?
4. Switch it off while it waits: does it start by itself, or only with Start charging?
5. Lock the car, let it sleep, and look in the morning (or the app): did it charge in the hours? The next evening, without touching
   anything: does it wait again? If not, the car forgets them when it sleeps, and they have to be sent again after every wake.
6. On a DC fast charger outside the hours: it has to start as always.
7. Two windows a day, the second a quarter of an hour after the first, in Park with the screen on: does the next one go out after the first charge has
   ended (Drive check log, "Cheap hours"), and does the car start again in it?
8. The same with the screen asleep from the first window on: what does the car do in the second, and the next day?
9. A charge through a night with the screen asleep: is its cost near the bill's, and does it say "Priced in your cheap hours"?

### Sound: equalizer, place, surround (to try in the car)

**In every build now, and still not confirmed in a car: using it is at your own risk. Its page says that it is new. Don't send it by
hand.**

Settings, Sound, and Media, More (`media/CarSound.kt`): only in a car whose Android has the car's sound library, and only while Fisker's
launcher is hidden, which sets the same things itself. Bass, mid, treble and place are no car signals: Android's `Equalizer(0, 1)`,
bands 0 to 2 with the plain numbers -10 to 10, and the car's own library `com.harman.audioeffect`, `Balance(1, 1)` (left -10, right 10)
and `Fade(1, 1)` (front 10, back -10). For the place only -10, 0 and 10 are known to be used; whether the steps between work is to be tried.
Only what changed goes out: while a finger drags at most four times a second, once at its end; all of it once at Driftwood's start and
for another driver, if anything was ever chosen. Any gear.

Deep bass and high treble are car signals, sent like the volume (any gear, `VhalBridge.writeTone`), the level plus 10, so 0 to 20:

| Signal | Written | Read back |
|---|---|---|
| Deep bass | `FISKER_BUS1_ICC_SUBBASSFRQAUDIOSET` (557847181) | `AMP_SUBBASSFRQAUDIOSETSTS` (557847228) |
| High treble | `FISKER_BUS1_ICC_HITREBFRQAUDIOSET` (557847182) | `AMP_HITREBFRQAUDIOSETSTS` (557847229) |

The car says how big its sound system is, in `getprop ro.vehicle.config.Audio_System`; an app can't read that itself, so Driftwood asks
through the car's ADB. Fisker's own sound page has the two outer tones at 2, whatever the amplifier reads, and so has Driftwood's. In any
other car the amplifier's readings decide: five sliders once both have read a number from 0 to 20, but not 0 for both (kept from then
on), else three.

| It says | Name on Fisker's sound page |
|---|---|
| 0 | Fisker Premium Sound |
| 1 | Fisker Premium Sound + |
| 2 | DJX 3D Surround |

Which of them this car has isn't known yet: "Premium" fits 0 and 1. The Drive log has the number and what the amplifier reads after
every start.

An outer tone goes out only once the driver set it (its slider, a preset, Mine or Reset). Until then the page shows "–" over it, and
holding it flat leaves it alone. Once Driftwood changed one in a car, it is 0 for a driver who never set it: what was there is gone.

`FISKER_BUS1_ICC_SURRNDCTRL` (557843784): 1 on, 0 off, in Park only (`VhalBridge.writeSurround`). By itself only at a car start
(`icc/CarStart.kt`, not after an update) or for another driver, and only when `AMP_SURRNDCTRLSTS` (557842811) reads the other one. The
bridge and the gear come later than Driftwood then, so it looks every 3 s for 5 minutes at most, and stops once the car drives.

After each change the Drive log has the amplifier's answers a second later, in this order: `AMP_LOFRQAUDIOSETSTS`, `AMP_MIDFRQAUDIOSETSTS`,
`AMP_HIFRQAUDIOSETSTS`, `AMP_BALSETSTS`, `AMP_FADERSETSTS`, `AMP_SURRNDCTRLSTS`, `AMP_SUBBASSFRQAUDIOSETSTS`, `AMP_HITREBFRQAUDIOSETSTS`
(`-`: nothing came). Their scale isn't known; if the last two follow the written value, flat is 10. When none of the readings for what was
changed has moved after three looks, the page says "The car shows no change", and for surround what the car kept (`SoundRules.unmoved`,
`surroundKept`). An amplifier that answers and says nothing about surround has none: then its row isn't there.

To try, music on, the volume low at first. The outer two first:

1. The name on Fisker's own sound page, if it is still there. After a start the Drive log says "sound system" with its number, and "the
   amplifier reads" with eight numbers. Write them down: the last two are deep bass and high treble (`-`: the amplifier says nothing).
2. Open the page. Five sliders or three? With numbers in both last places it should be five, whatever the size; both stand at "–". Move Bass
   once: the last two numbers in the log have to stay as they were. Three sliders: look at the two readings above in Car data (VHAL) too.
3. Something with a deep bass line: Deep bass to +10, −10, 0, a few seconds each. Is it heard, apart from Bass? Does the seventh number
   in the log go 20, 0, 10? The same with High treble (cymbals) and the eighth.
4. Bass, Mid and Treble to +10, −10 and 0: is each one heard, and do the first three numbers follow?
5. Drag Bass slowly from bottom to top: does it follow the finger, without clicks or gaps? Hold to hear it flat, a few times: flat at
   once, and the own sound back at once? In Settings, swipe up over the sliders beside their knobs: only the page may move.
6. The point on the driver's seat: does the sound move there? Then slowly to the passenger and to the back: does it move with it in steps,
   or jump? "Everyone" again.
7. Surround, off and on, in Park: is there a difference, and does the sixth number follow?
8. Bass +6, Deep bass +4 and "Driver", then lock the car, come back after half an hour, and restart the screen: is it still so?
9. Choose another driver, set another sound, and choose the first one again: does the first sound come back?
10. Are the volume, the indicator, the seat belt chime, the parking sounds and a phone call as before with Bass and Deep bass at +10 and "Back"?

The marks of the parts below (`OwnerPreview.tellsGuess`) are in every build but the owner's (`iccFast`), whose car they are being compared in.

### Parking sensors round the car (Stock look, read only; to confirm in the car)

`FISKER_BUS2_ADAS_USS_F0` to `F3` (front, left to right), `B0` to `B3` (back), `L0` to `L3` and `R0` to `R3` (sides, front to
back). Read by `icc/ParkSensors.kt` in one batch, only while the car is on the screen: 2 to 3 times a second in D, N or R below
15 km/h, every 2 s in Park (every 0.8 s while something is in sight there, so that no arc is older than 1 s), otherwise not at
all. The codes are known from cars with a Pulse, not yet through the head unit: 0 off, 1 to 8 the zone (1 taken as the nearest; front and sides use 1 to 4), 9 clear, 15 fault. Anything else draws
nothing. Until the check below went well (`ParkSensors.CONFIRMED`) a line over the arcs says to go by the car's own chimes.

To check: in the open, all 16 in Car data (VHAL) (9 or 0?). Then in D or R at walking pace towards a wall, front, back and
one side: which sensor changes, whether its number falls as the wall comes nearer, and whether the arcs agree with the
car's own chimes. What do they read in Park?

### Read in the background: trips and charging without an adapter (read only; to confirm in the car)

`icc/BackgroundCar.kt` is the only reader in the background: one request of at most 16 readings every 5 s while driving or
charging, every 30 s in Park (the tire lamps and the outside temperature always every 30 s), nothing while the car is asleep
(its screen dark for 5 minutes, and nothing charging), in Demo or without the bridge. While a page polls the same readings its
values are taken instead. Until the tests below went well (`BackgroundCar.CONFIRMED`) the trips say that their
energy is unconfirmed.

| Reading | Property | Taken as |
|---|---|---|
| Battery % | `FISKER_BUS1_BMS_PWRBATTRMNGCPSOC` (559940025) | as the car shows it, whole percent |
| Battery power | `FISKER_BUS1_BMS_BAT_MEASURE_POWER` (559944686) | watts, above 0 while the car uses it: 2575 in Park beside 373.5 V and 6.7 A (owner, 2026-12-27) |
| Range | `FISKER_BUS2_VCU_DRVGMILG` (559940393) with `VCU_DRVRNGVLD` (557843242) = 1 | km |
| Power | `FISKER_BUS1_VCU_HVBATTACTPWR` (559944444) | kW, + into the battery (seen on AC and DC while plugged in; the sign on the road is test 1) |
| Charging | the power at +1 kW or more, with `VCU_CHRGGUNSTRT` (557843257) = 2 or `VCU_CHRGDCHAGUNCNCTNINDCRLAMP` (557843255) lit | never while the car is out of Park |
| What the charger gave | `FISKER_BUS1_VCU_CHRGMODVEHTOTCHRGEGY` (559940012) | kWh; only its growth since the session began. Used for the energy so far and the cost while it is between 0.9 and 2 times what reached the battery, else the measured power counts |
| Outside | `FISKER_BUS1_ECC_OUTDT` (559939863) with `ECC_OUTDTVLD` (557842712) = 1 | °C |
| Tire lamps | `FISKER_BUS1_ESP_TPMS_WARNLAMPFL/FR/RL/RR` (557843119 to 557843122) | which tire is meant ("What is open, and which tire" below) |

A reading older than 60 s is dropped, the power on the road or while charging after 15 s: a gap isn't filled. A charge that
went on while nothing was read is written down from the battery % before and after it (3 % or more, and no more than 5 km
driven since), marked as roughly right.

To test in the car, the OBD adapter unplugged:

1. With a passenger reading, `VCU_HVBATTACTPWR`: below 0 while pulling away, above 0 while slowing down.
2. Drive ten minutes, then 3 minutes in Park: Battery, History has the trip with its kWh and its battery % from and to. Compare
   the kWh with the car's own trip page.
3. The trip planner: it starts from the battery % the car shows, not from 80 %.
4. Plug in, wait 5 minutes, unplug: the charge is there. Then one night at home with the car locked: one charge from the
   evening to the next start, with a ≈.
5. `VCU_CHRGMODVEHTOTCHRGEGY` before plugging in, while charging and after: does it start at 0 for each charge, and does it
   grow like the charger's own display?
6. `adb shell top` for some minutes on the road, with a page open and without: what the reading costs.

When these went well: set `BackgroundCar.CONFIRMED` to true.

### Charging in plain words (read only; to confirm in the car)

`ui/ChargeWords.kt` and `ChargeCodes` in `icc/LiveData.kt`. The names of the codes are known, none has been seen on a car yet:

| Property | Codes |
|---|---|
| `FISKER_BUS2_VCU_CHRGSTS` (557847179) | 0 not charging, 1 connected but not charging, 2 charging AC, 3 charging DC, 4 finished, 5 error |
| `FISKER_BUS2_VCU_VEHCHRGDCHGMOD` (557843265) | 1 in, DC; 2 out of the charge port; 3 to another car; 4 in, AC; 5 trunk outlet |
| `FISKER_BUS2_BMS_RMCHRGTI_TRGTSOC` (557847557) | minutes to the charge limit; shown as the time of day it is reached, to 5 minutes, only from 1 minute to a day |
| `FISKER_BUS2_VCU_SCCHRGCNT` (557843358), `FISKER_BUS2_VCU_FCCHRGCNT` (557843359) | how often it charged slow and fast, by their names; read once when the charging history opens |

The measured power goes before the code: at +1 kW or more it charges, below that it doesn't, whatever the code says. Until the
tests went well (`ChargeCodes.CONFIRMED`) what is said by the codes and by the car's own time is marked "unconfirmed".

To test in the car, in Park:

1. All five in Car data (VHAL), unplugged, plugged in, while charging, after Stop, after Start, when it has reached the limit, and
   unplugged again. Note each number next to what the car's own charging screen says.
2. While charging: Battery says "Charging, 80 % at ..." and Home's line "Charging done at ...". Is it the car's own time?
3. Stop charging: "Plugged in, not charging". Unplug: "Not plugged in".
4. At the end of the charge, the energy and the cost next to the charger's own bill.
5. Battery, History, Charging: do the two counts look like this car's life? One more fast charge: only the second one grows.

When these went well: set `ChargeCodes.CONFIRMED` to true.

### What is open, and which tire (read only; to confirm in the car)

`icc/OpenParts.kt` (what a value means), `icc/OpenWatch.kt` (when it is read, and the card as the driver gets out),
`ui/OpenCar.kt` (the car from above). Until the tests went well (`OpenParts.CONFIRMED`) it is marked
"unconfirmed" on Car, on Home's line and on the card, but for the windows that are settled.

| Part | Property | Taken as |
|---|---|---|
| Driver, passenger, rear left, rear right door | `FISKER_BUS1_BCM_DRFRNTDOORSTS` (557846579), `BCM_PASFRNTDOORSTS` (557846580), `BCM_LEREDOORSTS` (557842940), `BCM_RIREDOORSTS` (557842939) | 0 closed, 1 open |
| Trunk | `FISKER_BUS1_PLGM_TRSTS` (557843022) | 0 closed, 1 open |
| Door windows | `FISKER_BUS2_BCM_AP_FL_LEFRNT/RIFRNT/LERE/RIREWINPOSNINFO` | 0 up, 96.5 down (seen for the front left one) |
| Small rear windows ("doggy windows"; at 95 % down they count as all the way down) | `FISKER_BUS2_BCM_AP_TL_LERE/RIREWINPOSNINFO` with `..._LERE/RIREWINSTS` | two scales, see "Windows" above (both seen) |
| Rear window | `FISKER_BUS2_BCM_AP_RW_WINPOSNINFO` (559940454) | 0 closed, 98 open, where the doggy windows have 0 closed too; else a guess |
| Roof | `FISKER_BUS1_BCM_SUNROOFPOSNINFO` (557842952) | 0 closed, 100 all the way back, seen on a car's bus as its roof opened; by VHAL not compared yet |
| Tire lamps | `FISKER_BUS1_ESP_TPMS_WARNLAMPFL/FR/RL/RR` (557843119 to 557843122) | 0 off, 1 lit, 2 blinking; all four alike: it doesn't say which |

The hood isn't in it: whether `BCM_FRNTHOODLIDSTS` is the hood is in doubt.

A part counts (it is shown open, is told on the card and on Home, and can be said to be closed) only once this car has said both,
closed and open. What was seen is kept on the car (`open_parts`). The front left window counts from the
start, a small one once it was seen closed. Before that an open door or window reads "may be open". The rear window never counts, not even once both of its
values were seen, as nobody knows which of the two is closed (`Part.guess`): so the page says "Doors, windows, trunk and roof closed", and
"All closed" only comes back with test 1. A value that isn't in the table is no reading.

Read in one request: every 2 s for the first minute of a stop, then every 5 s for 10 minutes or until the driver's door was
opened and closed again; every 2 s while Car is in front (5 s on the road). A stop begins in Park after the car was driven, so
nobody who gets in sees the card. Elsewhere the pages use the readings they had (every 10 s).

To test in the car, in Park, Car data (VHAL) open:

1. All closed: write down all of the table. Then open and close each part once and read it again, the roof and the rear window
   also half way. Do 0 and 1, and 127.5 and 0, stand for what the table says? On a car with the wheel on the right: is
   `DRFRNT` the driver's door, or the left one?
   Which end of the rear window's scale is closed? Put that in `OpenParts.isOpen` and take it out of `Part.guess`.
2. After that, with all closed: Car says "Doors, windows, trunk and roof closed". Open each part once more: the right one opens on the car.
3. Drive a little, park, lower one window, open your door: the card names it. Raise it: the card goes. Close the door and open
   it again: no card. Drive and park again with all closed: no card. Then with the card on the screen shift to R: it goes at once
   and the camera is free.
4. The same with Settings, "Tell me what's open" off, and in camping mode: no card.
5. The four tire lamps with no warning (0?), and next time a tire is low: which one changes, and to what. After a tire reset: do
   all four light up while the car learns?

When these went well: put the right scales in `OpenParts.isOpen`, set `settled` for what is right on every car, and
`OpenParts.CONFIRMED` to true.

### Car health (read only; to confirm in the car)

`car/CarHealth.kt`, `car/HealthWatch.kt`. Twenty signals, two requests, once 20 s after each start and when the page opens or
"Look again" is tapped. Until the tests went well (`CarHealth.CONFIRMED`) the page says that the car's own warnings count.

| What | Property | Taken as |
|---|---|---|
| 17 lights | `FISKER_BUS2_BCM_*FLT`: `LELOBEAM`, `RILOBEAM`, `LEHIBEAM`, `RIHIBEAM`, `LETURNLAMP`, `RITURNLAMP`, `LEDRL`, `RIDRL`, `LEPOSNLAMP`, `RIPOSNLAMP`, `LEFRNTFOGLAMP`, `RIFRNTFOGLAMP`, `REFOGLAMP`, `RVSLAMP`, `LICPLATELAMP`, `HIBRKLAMP`, `LOBRKLAMP` | 0 nothing, 1 broken; by their names |
| Brake pads | `FISKER_BUS2_ESP_BRKPADWEARWARN` (557847083) | 0 nothing, 1 worn; by its name |
| Coolant | `FISKER_BUS1_ECC_COOLTLVLWARN` (557847246) | 0 nothing, 1 low; by its name |
| Key battery | `FISKER_BUS2_PKC_BATTERYSTS` (557847081) | 1 weak; reads 0 on a healthy car (seen) |

Except for the key, a 1 is told as broken only when this car has said 0 for the same signal before (`car_health`). One that has always
read 1 may mean something else, or a part that was worn before: the page says "One thing isn't clear yet" and names it, never "Nothing
found". Any other number is no reading. The page never says that the car is fine.

To test in the car: all twenty in Car data (VHAL), in Park, first with everything off, then with the low and high beam, the turn
signals, the fog lights and the brake and reverse lights on (somebody on the brake). Each must read 0 on a healthy car; note the
ones that don't, they show as "isn't clear yet". Then the page: "Nothing found", and the odometer of the driver display. If a bulb can be unplugged safely: which
signal changes, to what, and does it need the light to be on?

When these went well: `CarHealth.CONFIRMED` to true, and out with every signal that isn't what its name says.

### Left and right in the Road view (read only; to confirm on the road)

`road/RoadDecode.kt`, the one place where a side is worked out. Until now code 0 was taken for the left, and a driver saw the cars on the
right on the left, beside lane lines that were on their right sides.

| Property | Taken as |
|---|---|
| `FISKER_BUS2_ADAS_OBJ1_LATDISTSIGN` (557847385), and the same of `OBJ2` to `OBJ8` | 0 right, 1 left; anything else: the object isn't drawn |
| `FISKER_BUS2_ADAS_OBJ1_LONGDISTSIGN` (557847384), and the same of `OBJ2` to `OBJ8` | 0 ahead, 1 behind; anything else: the object isn't drawn |
| `LEFTLANETYPE`, `RIGHTLANETYPE`, `LEFTLANEWIDTH`, `RIGHTLANEWIDTH` | their side by name, no code |
| `LANECRVT` | the bend's radius in metres, + to the left, 0 or from 3150 on straight. **A guess**: the owner's car has only ever read straight, so neither the radius nor its side was seen |

No recording has the two sign codes yet. Settings, Road view, "Swap left and right" turns the cars, never the lines, for a car that
has it the other way.

**Test, with a passenger looking.** 1. Two lanes one way, overtaken on the left: the car comes up and passes on the left of the picture.
Overtake one on the right: it falls back on the right. 2. After three blind spot warnings with the Road view open the Drive log has "Road
view: left and right are as they should be", or "look swapped": send that line. 3. On a long bend to the left, does the road in the
picture bend to the left, and does the car ahead stay in its lane? "Record 3 min" on such a bend shows what `LANECRVT` reads.

### The speed limit the car reads (read only; to confirm on the road)

`nav/guide/CarLimit.kt`. One request every 2 s, only while the map page is in front and the car is driven. Shown, never a warning.
Until the test went well (`CarLimit.CONFIRMED`) the badge says "unconfirmed".

| Property | Taken as |
|---|---|
| `FISKER_BUS2_ADAS_TSRSPEEDLIMIT` (557843490) | the limit, 5 to 160; anything else is none |
| `FISKER_BUS2_ADAS_SPEEDLIMITUNIT` (557843487) | 0 km/h, 1 mph; anything else: nothing is shown |
| `FISKER_BUS2_ADAS_TSRSTS` (557843434) | 2 camera and map, 3 camera, 4 map; anything else (1 off, 5 error): nothing is shown |

The codes are known from cars with a Pulse, not yet through the head unit. A limit older than 5 s goes.

To test, with a passenger reading and no route: the three values just after a speed sign, on a road without signs, and in another
unit's country if you come by one. Does the badge follow the sign, how soon, and does it go where the car knows none?

When this went well: set `CarLimit.CONFIRMED` to true.

### The car's own pictures (Stock look, to compare in the car)

The Stock look reads its pictures and its font from Fisker's launcher on the car (`ui/StockArt.kt`: names only, nothing is
copied or kept). Where one can't be had Driftwood's own icons stand in, and the climate page's controls on its plain ground; the menu's Home key is always Driftwood's own mark. How each
picture fills its place hasn't been seen on a car. To check, by day and at night: Settings, Theme, Stock; then compare the menu, the status bar, Home and
the climate page with a photo of Fisker's launcher. A box drawn twice, a missing row of dots or a picture of the wrong size:
note which picture it is, its place is in `stockPlace`. A picture with too few pixels for its place (under 85 %, `SHARP_FROM`) is
enlarged along smooth curves (`stockEnlarge`), down to 30 % (`ENLARGE_FROM`). In a build that brings backup drawings of its own (`ui/BackupDrawings.kt`)
those are drawn instead, for it and the others of its set (`stockSet`: the menu, the Wi-Fi signs, ...), lit or not; the log then says once "stock art: too few pixels in some of the car's own". The log line "stock art: 46 of 56" says how many are the car's own.

### Phone calls (owner's car only; to try in the car)

The Phone page makes and takes calls through the phone that is connected by Bluetooth, the way a headset does (`phone/Calls.kt`).
It writes nothing to the car's signals. Not proven yet: whether the phone follows every key, the sound with Fisker's launcher hidden,
the wheel's button, and what the car does with a call in Reverse. All in Park, with a friend who has a second phone. **Never dial
an emergency number to try it.** Once with Fisker's launcher hidden, then steps 2 to 7 again with it shown.

Before the page is switched on, with Fisker's launcher hidden:

1. The friend calls. Does the car ring? Answer on the phone itself, choose the car for the sound there, talk for a minute: do both
   hear each other, is there an echo? Silent with the car chosen: stop here, it isn't Driftwood.

Then tap the phone in the menu, "Turn on":

2. Contacts and Recents: is it your phone's own list, with names? Is the text about Bluetooth settings there although contacts are allowed?
3. The friend calls: does the card come? Answer, talk for a minute, mute, unmute, hang up. Again, and decline. A third time with the
   screen asleep: does it wake for the card? The keys count once they have been there for a second.
4. Call the friend from Recents and hang up while it rings. Call again and talk: do you hear it ring, then both voices?
5. Call a number with a menu: do the keys work? In the same call "Use the phone", then "Use the car": does the sound move?
6. Foot on the brake, Reverse while it rings, then during a call: nothing over the camera, and the card or pill comes back after it.
   Where is the sound then? If on the phone: does "Use the car" bring it back?
7. Music before and after a call: does it stop and go on? With directions on: nothing spoken during the call. Play / pause on the wheel does nothing.
   A ring while Driftwood listens to a voice command: the music stays silent until the call is over, then it goes on.
8. A second call while you talk: "Answer and hold", then "Swap", then hang up both, one by one.
9. A second phone connected too: it rings while you talk on the first. Decline is there, Answer isn't. Hang up, then answer the second.
   Connect or pair a phone during a call: the call stays.
10. Settings, General, Car buttons, "Press a button": the phone button on the wheel. Is it key 284? Only then switch on "Phone button on
    the wheel" (Fisker's launcher hidden): one press answers, one hangs up (not in
    the first two seconds after answering). The left scroll wheel pressed in a call mutes.
11. During a call close Driftwood (`adb shell am crash org.oceanlive.nova`): the call goes on, the pill comes back. After it: is the
    microphone as before? The same after a call in which you muted it and hung up.
12. An iPhone in CarPlay: the page says to call from CarPlay. Another phone rings while CoastPlay is in front: the small pill.
13. Start a call on the phone, then wake the car with it: is it on the page, is it heard, does "No sound? Use the phone" come?
14. Contacts switched off on the phone: the hint comes. On again and "Read again": the names come.
15. Switch the page off in Settings: a call works as before.

One step fails: switch the page off, nothing else has to be undone. All good: one drive with a passenger who taps, with a ring just as
the car leaves Park. Then `Calls.CONFIRMED`, and the two permissions move to the main manifest.

### Signals the write checks rely on (to be read in the car)

First reading, one car, parked, about a minute after the head unit started, screen asleep:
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

### Profile position guide and wheel recall preview

Manual adjustments on one Ocean isolated steering Y as tilt (up decreases Y) and Z as reach
(toward the driver increases Z). The profile reader preserves the previous serialized keys.
Seat and mirror readings are for comparison only.

Powered recall is disabled in all builds, with a separate owner-only check. Its tests use
a fake clock, column feedback and transport. No key, phone, profile switch or wake event
triggers motion. The preview uses the existing steering control and stop retries. The timer
requests a stop on a separate thread but shares the same serialized bridge. It cannot
interrupt a blocked write or run after process death. A persisted stop can only help on restart.

Before enabling powered recall, validate reach direction, pulse calibration, run-on, switch
override, fresh Park feedback and loss of the process or transport on a controlled test rig.
Require an independent bound on travel after a lost stop. Do not infer a safe bound from
simulator timing. Driver selection recall remains out of scope pending that validation.
