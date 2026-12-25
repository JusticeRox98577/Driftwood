# The driver display: layouts, safety, and what is missing

What Driftwood draws behind the steering wheel, what must be on it whatever a driver picks, and the check of its lights
against the public rules. How the display is reached and what switches it is in [nova-app.md](nova-app.md), "Driver display".

**Status (December 2026): built and tested as pictures. No hardware yet, and not for the road:** 28 of the things such a
display must show have no known source on this car, and the box can't put the car's own display back by itself yet. See
[What is missing](#what-is-missing). Until all of that is there, the app itself only shows it in Park, in the Demo and as a
preview.

## Two uses, the same parts

| | Who draws speed, gear and warnings | What Driftwood fills |
|---|---|---|
| **The whole display** | Driftwood, through our box with a second video output | All of it. The box puts the car's own display back when Driftwood stops or can't read something |
| **A part of the car's own display** | The car's own instrument program, as always | One rectangle it is given: map, song, one line. No speed, no gear, no light of ours |

Whether the car allows the second one isn't known. Here it is only a function of a rectangle
([below](#a-part-of-the-cars-own-display)).

## The layouts

The car's display is 1920 x 360 at 60 Hz: more than five times as wide as high. Everything is drawn for that first, in three
thirds of 640 beside each other. **The middle third is the same in every layout**; what a driver picks (Settings, Driver display,
Layout, each shown there as a small picture of itself) is what stands left and right of it.

| Layout | Left | Right |
|---|---|---|
| **Map, speed, turns** (`THIRDS`, what OV Oops starts with) | Driftwood's own map, the road ahead up, the car low; the song on it as a card at the bottom left | the next turn with distance and street, below it arrival, distance to go and battery there |
| **Calm** | title and artist, in words only | the same turn in words, without a card |
| **Music** | the song big: cover, title, artist, progress; the map while nothing plays | as in the first one |
| **Gauges** | the power gauge and the efficiency of Driftwood's first display: only in the looks other than OV Oops, which start with it | as in the first one |

What isn't there has no place kept for it:

- No song: the map alone. No map (no position, no network copy, or it failed): the song big in its place. Neither: the plain
  ground. The rest of the display goes on as if nothing had happened.
- No trip: this drive, in Park the last one, with its average and what it used. The range stands under the speed already; it has
  this place too only while there is no drive to tell of. In Calm nothing.
- Another app's turn (Google Maps, Waze): arrow, distance and street without the line below; without a street "From Waze".
- No position for six seconds while the car moves: no arrow, no distance, only "No position now. The trip goes on when it is
  back", and the map fades. The turn may lie behind the car by then.
- The wheel on the right changes nothing: speed is in the middle, left is left.

**The middle third:** the turn signals at the two ends of the row above, time and outside temperature in its middle; the speed
large under it with its unit, the speed limit beside it on the right; the warnings' words; gear below left, battery percent and
range below right; between them one quiet word on what the car does (the cruise control, else the power now; in Park "Ready")
over the lights a driver may hide. Gear, that word and the percent stand on one line; the lights that are on stand together in
the middle under it.

**The map is made once,** in Park, and stays until the display closes: making or closing one holds up the thread that draws the
speed. The camera, a song or the charge is drawn over it, and it rests meanwhile (2 pictures a second at most). A map that fails, or
couldn't be had when the car was started, is closed or tried again only in Park; until then its place shows the song or stays
plain. By night and by day it is the same map, painted again. Its sizes come from the glass and not from what Android thinks of
the display (`NavMap.GLASS`): on 1920 x 360 street names 25 high, the route 13 wide, the car's arrow 50 high. No buildings, no
road shields.

**The pictures in this repository show a drawing of a map,** in the live one's colours and sizes, labelled "Demo map". The live map
has not been seen on such a display yet: how long the road ahead is and how many names there are is to be looked at on a box.

A map across the whole width, as a taller display has it, isn't offered here: speed and lights need the middle third, and what
would be left of the map are two strips with no road in between.

**A taller display** (less than 4.6 times as wide as high, for a box with another screen) has other places: the lights in one band
along the top, speed, gear and battery on the driver's side, the map from edge to edge under them; Gauges as it was. That is
`ui/ClusterBoard.kt`.

Where everything stands is worked out in one place, `cluster/ClusterLayouts.kt`, for any size of the display. The screen
(`ui/ClusterThirds.kt`) draws into those rectangles and nowhere else. OV Oops has its own night and day colours; the other looks
offer all four in theirs. Numbers and words are in Nunito Sans in every look: its figures are all equally wide, so the speed
doesn't jump sideways.

### While the car charges

In Park, once the car has charged for three seconds, every layout changes by itself, without any movement:

- **left** the song; the map, if a trip goes on after it;
- **middle** the battery percent as the big number, a wide bar with a mark at the limit, and beside it "to 80%", in words, so that
  nobody takes it for a road sign. The speed is small, where the battery was (52 of 360 high). Gear and every light stay exactly
  where they are;
- **right** the power now, energy added, when it is ready, and range.

Each of them shows only when the car gives it (`cluster/ClusterCharge.kt`) and is left out otherwise; nothing is worked out from
something else. "Ready" is the same time the Battery page has. As soon as the charge ends or the gear leaves Park the drive is back,
in the same picture.

## What is never up for choice

In every layout and look, at any size, by day and at night:

- speed with its unit, gear (P R N D, the one that is in on a bar of the accent), battery percent;
- every light of `Telltales.MANDATORY`, each in its own place with its own symbol and colour, on its own black ground. The
  colours are fixed and no look touches them; red ones stand left of the speed, amber ones right of it, the high beam beside the
  left arrow;
- the turn signals, green, lit exactly while the car's own lamp is lit, so a lamp that has failed shows the way the car means it.
  Dark, there is no arrow, as for every other light (FMVSS 101 S5.3.1(e)). The one light Driftwood lets blink itself is the
  tires', once a second, while the car says that its pressure warning has a fault (FMVSS 138 S4.4(c)(2));
- the warnings in words between the speed and the gear, red ones first; what doesn't fit is counted ("+ 2 more").

**How many fit at once: all of them.** The 19 lights and the two arrows each have a place of their own, so none ever waits for
another, moves or goes; red ones least of all. Only the words have one line: two warnings where they fit, else the first red one and
the number of the others.

**Nothing covers or crowds them.** `ClusterPlacesTest` checks all layouts at 20 sizes, six of them as flat as the car's, both
sides of the wheel, with and without a trip, driving and charging: no two of these places overlap, all lie on the display, and
nothing else stands in one. On the car's display the lights are 4 or more apart from row to row and 6 or more side by side.
`ClusterBoardScreensTest` looks at the finished pictures too: each lit light is there in its colour, each dark one is dark,
and between the figures of the speed there is nothing but the ground.

**Sizes** on the car's display, in its pixels, against those of the display Driftwood had before on the same glass:

| | Before | Now | On a glass 9.8 in across |
|---|---|---|---|
| Speed, letter size | 112 | 200; 173 for three figures, and always in km/h | figures 18 mm, 15.5 mm high |
| A light | 25 | 40 | 5.1 mm |
| The high beam, lit area | 2.2 mm² | 62, of which the light is 51 x 38, filled | 20 mm² (FMVSS 108 S9.5.1 asks for 17.8) |
| A turn signal, lit area | 3.7 mm² | 63, of which the arrow is 53 x 45 | 18.4 mm² (FMVSS 108 S9.3.4.1 asks for 17.8) |
| BRAKE, PARK, ABS | symbol only | the word, 35.7, with its symbol | capitals 3.2 mm high (FMVSS 105 and 135 ask for 3.2) |
| Gear that is in | 11 | 36 | capitals 3.2 mm |
| Battery percent | 54, on a trip 19 | 33, charging 150 | figures 3 mm, 13 mm |
| The warnings' words | 13 | 24 | capitals 2.2 mm |
| Everything else | | 24 or more; only the word LIMIT is 20 and the map's credit 18 | |

9.8 inches is the published size of the Ocean's driver display. The millimetres follow from it and from 1920 x 360, and are to be
measured once.

**Contrast**, by the WCAG formula, checked in `ClusterReadingsTest` for every look by day and at night: every light on its
black ground 7:1 or more (red 7.1, blue 8.7, amber 11.6, green 11.6); speed, unit, gear and battery percent 7:1 or more
(OV Oops 21:1, on its cards 15:1 at night and 17:1 by day; its unit is quieter, 7.5:1 and 9.6:1). Under the
letter of the gear the accent is darkened, by day paled, until the letter has its 7:1. By day a light that is lit brings its black ground with it, as big as its place; an arrow's stays until a
second after the last flash, so that nothing but the arrow itself blinks. A dash for a light that can't be read has no ground.

The red leans to orange, because a pure red reaches only 5:1 on black. FMVSS 101 allows it ("red may be red-orange", Table 1,
note 4).

**Old or missing is missing.** Every signal of the car has its own time after which it counts as gone (`Signal.staleMs`, about
three times what lies between two of its frames; no default, so none is forgotten): half a second at most for speed, turn signals,
collision warning and hands on the wheel, two seconds at most for the rest. The gear is dropped after a second without news from the box.
A number then becomes a dash. A light that isn't read shows a dash in its place and the line says how many; it is never shown as off.

**A number that means nothing is missing too.** Each light's signal names its values one by one: dark, lit, and for the tires
blinking (`LampCodes`). Any other value, an error code or one nobody has seen, is "not read", never "off", and counts so for the
road. The same for a speed over 260 km/h, a percent over 100 and the like (`Telltales.valid`).

**The speed is never too low.** A part of a mile or a kilometre an hour counts as a whole one (UN R39 5.4: not below the true speed,
at most 10 % and 4 km/h above; tested from 0 to 200 km/h in both units).

**The check after switching on:** every light lit for 2.5 seconds, in Park only, and only when the car was read as off and then
as on: a link that was gone for a moment lights nothing.

**The reversing camera** and its rules are as they were (nova-app.md): in R the camera takes the place of the map or the song. That
third is 640 x 360, the shape of the picture itself; the middle stays as it is, the right third is empty.

**No video, nothing that moves to be looked at.** New are Driftwood's own map and the still cover of the song. The map turns by
30 degrees a second at most, not at all for bends under 3 degrees or while the car stands, and draws 30, 15, 6 or 2 times a
second depending on how late the display's own frames come (`cluster/MapPace.kt`). Without a position, a network copy or a
working map its place is the plain ground; without a song nothing is said about it. Red, amber, green and blue are the lights' alone:
nothing else uses them, except a map's parks and water and, in Gauges, its own power panel. The map has quieter colours here than in Navigate
(`MapPalette.calm`): a darker land at night, streets only a little lighter than it, the route by 4.5:1 or more (in OV Oops its own
purple, 6.0:1 at night and 5.5:1 by day), names by 7:1. It runs out into the ground at its edges, so the route ends before the
speed begins.

## The rules, and our lights

Read for this table in December 2026: FMVSS 101, 102, 105, 108, 126, 127, 135, 138, 141, 208, 305 and 305a in the eCFR (49 CFR
571); UN R121 with its Table 1 (symbols of ISO 2575:2004), R13-H, R39, R48, R79, R100 and R152. This is our own reading, no
legal opinion and no approval.

"Source on this car": whether Driftwood can read it today on a box. "Where to look": readings of the car's own screen
computer whose names suggest it. **None of them has been compared with the car's own light.**

| Required | By | Our light | Signal it needs | Source on this car | Where to look |
|---|---|---|---|---|---|
| Speed, with mph (US: mph, or mph and km/h) | FMVSS 101 Table 1; R39: never below the true speed | speed | vehicle speed | **No.** The box's firmware always sends 0 (`report_state`), so a dash shows | `ESP_VEHSPD`, `ICC_DISPVEHSPD` |
| Gear positions and the one that is in | FMVSS 101, 102 S3.1.4; R121 no. 34 | P R N D | gear | From the box, once its frame is set up on the car | `VCU_GEARSIG` (1 = P seen) |
| Brake system malfunction, red, the word "Brake" (US) | FMVSS 101, 135 S5.5; R121 no. 25; R13-H 5.2.21 | BRAKE | brake fault, fluid, brake force distribution | **No** | `ESP_FLTINDCN_EBD`, `IBOOSTER_WARNON` |
| Parking brake on, red | FMVSS 135 S5.5.1(c); R121 no. 28 | PARK (new) | parking brake state | **No** | `ESP_SYSSTS_EPB`, `ESP_FLTINDCN_EPB` |
| ABS malfunction, yellow, the word | FMVSS 101, 135 S5.5.5(d); R121 no. 26 | ABS | ABS fault | **No** | `ESP_FLTINDCN_ABS` |
| Brake lining worn, where the car warns electrically | FMVSS 135 S5.5.1(d); R121 no. 37 | BRAKE, as its second source | lining wear | **No** | `ESP_BRKPADWEARWARN` |
| Electric brakes: no power for them, or too little left | FMVSS 135 S5.5.1(e) | BRAKE, third source | brake power supply | **No** | `IBOOSTER_WARNON` may be it |
| Electric brakes: a control circuit failed | FMVSS 135 S5.5.1(f) | BRAKE, the same source | the same | **No** | the same |
| Braking by the motors failed, where it is part of the service brake; yellow with "RBS" or "ABS/RBS", or under the common red "Brake" | FMVSS 135 S5.5.1(g), S5.5.5(b), (d)(6) | BRAKE, fourth source | its fault | **No** | none found; whether this car's is part of the service brake isn't known either |
| Stability control malfunction, yellow | FMVSS 126 S5.3; R121 no. 43 | ESC | ESC fault | **No** | `ESP_FLTINDCN_TCS` |
| Stability control off, yellow | FMVSS 126 S5.5 | ESC OFF (new) | ESC switched off | **No** | `ESP_LAMPSWTOFFINDCN` |
| Airbag readiness | FMVSS 208 S4.5.2; R121 no. 22 | airbag | airbag fault | **No** | `ACU_AIRBAGSYSALRMLAMPSTS` |
| Passenger airbag off, yellow, in words, seen by the passenger too | FMVSS 208 S19.2.2; R121 no. 24 | none, on purpose: this car shows it on the centre screen, where it must stay visible | | | `ACU_PASS_AIRBAG_LED` |
| Seat belt | FMVSS 208 S7.3; R121 no. 21 | belt | driver's and passenger's belt | **No** | `ACU_BUCSWTSTFRNTDRVR` |
| Rear seat belts | FMVSS 208 S7.5(c), for cars built from 1 September 2028: not this one | would be the belt light | each rear belt | **No**; not counted below | none found |
| Drive battery: its control failed | FMVSS 305a S11.2, for cars built from 1 September 2027: not this one. Asked for all the same: without it such a fault would light nothing here | drive system, as its second source | battery fault | **No** | `VCU_BATTFLTINDCN`, `BMS_ALRMLAMP_FS` |
| Drive battery too hot (a thermal event): seen and heard within 3 minutes, for 5 minutes at least | FMVSS 305a S13, from the same day | drive system, third source: "stop safely" | battery alarm | **No**. The sound isn't there either | `VCU_MONRPWRBATTTHERMRUNAWAYALRM` |
| Low tire pressure, yellow | FMVSS 138 S4.3; R121 no. 42 | tire | the car's tire light, or all four pressures | **No** | `ESP_TPMS_WARNLAMPFL` and three more |
| A fault of the pressure warning itself: the same light blinks for 60 to 90 s after switching on, then stays lit | FMVSS 138 S4.4(c)(2) | tire, blinking while the car says so | the same signal's third value | **No** | the same: 2 is taken as blinking |
| High beam, blue | FMVSS 108 S9.5; R121 no. 3; R48 6.1.8 | high beam | high beam lamp | **No** | `BCM_HIBEAMOUTPCMD` |
| Turn signals, green, flashing with the lamps | FMVSS 108 S9.3; R121 no. 5; R48 6.5.8 | arrows | each lamp, lit or dark now | **No** | `BCM_LETRUNLAMPOUTPCMD`, `BCM_RITRUNLAMPOUTPCMD` |
| Hazard lights | FMVSS 108 S9.8.1: both arrows together do; R121 no. 6, note 4 | both arrows | the same two lamps | **No** | the same, `BCM_DANGERALRMLAMPSWTSTS` |
| Rear fog light, yellow (where fitted) | R121 no. 8; R48 6.11.8 | rear fog (new) | rear fog lamp | **No** | `BCM_REFOGLAMPOUTPCMD` |
| Position and front fog lights, green | R121 no. 7, 19; R48 6.3.8, 6.9.8 | none. The position lights' one isn't needed where the display lights up with them | | **No** | `BCM_POSNLAMPOUTPCMD`, `BCM_FRNTFOGLAMPOUTPCMD` |
| 12 V supply, red | R121 no. 12 | 12 V | 12 V voltage | **Yes**, the box measures it (light under 11.8 V). A charging fault of the car: no | |
| Emergency braking failed or off, yellow | R152 5.5.4, 5.4.3; FMVSS 127 S5.4 (cars built from September 2029; NHTSA proposed 2031 in November 2026) | AEB (new) | emergency braking state | **No** | `AEB_REAEB_STS`, `ADAS_FLTINDCR` |
| Collision warning | R152 5.5.1; FMVSS 127 S5.1.1: red, with a sound, near the line of sight | collision (new) | the warning itself, at once | **No** | `ADAS_AEBWARNSTS` |
| Hands on the wheel, while the car steers | R79 5.6.2.2.5: a picture, red after 30 s, with a sound | hands (new) | the car's request | **No** | `ADAS_HOD_HANDSONWARNREQ` |
| Ready to drive | FMVSS 305 S5.4.6.1; R100 5.3 | "Ready" beside the gear | ignition, gear | From the box | |
| Power steering, drive system, reduced power, door open, low battery | the car's own warnings | five lights | one each | **No** (low battery comes with battery percent, which isn't read either) | `EPS_FLTINDCN`, `VCU_VEHSYSFLTLAMP`, `VCU_DRVPWRLIMINDCRLAMP`, `BCM_DRFRNTDOORSTS`, `BMS_BAT_SOC_USABLE` |
| Sound for pedestrians | FMVSS 141 | nothing to show: the rule asks for no light | | | |

Also from the rules, and how it is met:

- **No shared place** for brake, airbag, tires, ESC, high beam, turn signals and seat belt (FMVSS 101 S5.5.2; R121 5.5.1.3):
  every light has its own.
- **A light is dark** unless its condition exists or during the check (FMVSS 101 S5.3.1(e)): a light that can't be read shows
  a grey dash, not a dimmed symbol.
- **A light with several sources** counts as read only with all of them (`LampPart`): BRAKE has four, the drive system three.
- **Nothing cancels them** (FMVSS 101 S5.5.6): no tap, no setting. Settings shows them locked.

## What is missing

These keep the whole display off the road. The first group is built into the app: `cluster/RoadUse.kt` counts what has no
source, and Settings, Driver display, "Not for the road yet" lists it.

**Signals nobody has found yet** (28): speed; battery percent; brake fault and with it worn pads, brake power and braking by the
motors; parking brake, ABS, ESC, ESC off, airbag, seat belt, tires, high beam, left and right turn signal and with them the
hazard lights, rear fog, emergency braking, collision warning, hands on the wheel, power steering, drive system and with it the
battery's fault and heat; reduced power, door, low battery. A light counts as found when its signal is in `Signals.ocean`
(`car/Signals.kt`), with every value it can have and how long it counts, after it was compared with the car's own light on a car,
lit and dark.

**The box** must drop the relay when CLUSTER_HEARTBEAT stops or says "not alive". That part of its firmware isn't written yet, and the
whole road lock hangs on it. `Msg.CLUSTER_SINCE` is the firmware version that has it (none today): until the box in the car
reports that version or a later one, Driftwood isn't the driver display on the road, whatever it can read, and Settings says "This
box can't switch back to the car's own display yet. Use it in Park only."

**What the app can't check by itself:**

1. The longest gap between two frames on a box: going into R and out of it, a song that starts, dusk, a trip that begins. Not
   measured, as there is no box yet; to be written down here. From 350 ms on the road goes back to the car's own display until Park.
2. How long a warning takes from the car's network to the glass. The turn signals and the collision warning need it short.
3. The speed shown must never be below the true one (R39 5.4: at most 10 % and 4 km/h above). Whether the car's network
   carries the true speed or the one for the display has to be compared on a road with a GPS.
4. The sounds. The rules want a sound for the seat belt, the collision warning and hands off the wheel. Whether the car still
   makes them, and the turn signal's tick, while its own display is switched away isn't known.
5. Brightness at night: two levels at least, and lights that never go dark (FMVSS 101 S5.3.2, S5.3.3). Driftwood changes between day
   and night; the glass's own brightness isn't in our hands yet.
6. The car's other messages: its driver assistance writes texts and pictures on its display that Driftwood doesn't have.
7. Real sizes, colours and contrast on the glass, in sun and in the dark, the live map's among them.
8. The rear camera: a picture that freezes without the camera saying so still counts as live, with its guide lines
   (`cluster/ReverseCamera.kt`). It has always been so.
9. The approval of the car itself. Changing a required display can end it, and in many countries the insurance with it.

## When it may be there

`RoadGate` decides ten times a second and speaks through the heartbeat:

- **In Park** (the box reads P): always.
- **Leaving Park:** only when nothing is missing. Else the heartbeat says "not alive" at once and the box puts the car's own
  display back.
- **On the road:** when a light, the speed or the gear wasn't read for a second in all of the last five, the same. One good reading
  between two gaps doesn't wipe them out. Then it stays the car's until Park.
- **After a freeze:** when this screen stood still for 350 ms, the box has switched to the car's own display or is about to
  (`Session.CLUSTER_STALE_MS`, 400). It stays that until Park too, so the two never take turns at speed.
- It never takes the display over while the car is out of Park, or while no gear is read.
- **The Demo** shows on the display only while the box reads P, never sample numbers in a car that may move. Silence isn't Park: only
  where there is no box controller at all, on a table, and no car was ever heard, does it show without.
- **The preview** on the centre screen isn't the driver display and always works.

Whatever is on our output while the car has the road: speed, gear, battery and lights as far as they are read, no map, no song, and
the words "The car's own display takes over. ... If you still see this while driving, stop when it is safe."

## A part of the car's own display

`ClusterInlay(view, extras, place, displayHeightPx, wants, freeTop)` in `ui/ClusterInlay.kt` draws the same map, song and line into
`place`, a rectangle in the display's pixels, and nothing outside it. `displayHeightPx` makes its words as big as on the whole
display. `wants` leaves parts out: without it there is no next turn of ours (`INLAY_PARTS`), because the car draws its own and there must
never be two arrows. `freeTop` keeps that many pixels at the top plain, for a card of the car's own: no map, no route and no word
goes there. The map draws 15 times a second at most. Which part goes where is `InlayPlaces` in `cluster/ClusterLayouts.kt`:

- **the left third, 640 x 360** (the likeliest): exactly the left third of the whole display, map and song card;
- **the left two thirds, 1280 x 360,** or **a place in the middle, 1050 x 360 with 100 kept free:** the map across it, the song's card
  at the bottom left;
- **low** (under 200 high): no map, which would have no road ahead to show, but the song's card, or the one line while nothing plays;
  **small** (under 100 high or 300 wide): one line with what matters most;
- **no map to be had:** the song big; **neither:** the plain ground;
- **charging in Park:** in the map's place percent, power now, the bar with the limit, energy added, ready at and range, each only when
  the car gives it. In 640 the song lies under it from edge to edge, from 1000 on it has the left to itself, as on the whole display.

In a rectangle that doesn't begin at the display's edge, what doesn't fill it stands in its middle.

It has no speed, no gear and no light, so `RoadGate` has nothing to say about it. Whoever gives it a rectangle must make sure
that nothing of the car's own lies under it.

## Tests

`ClusterPlacesTest` and `InlayPlacesTest` (the rectangles), `ClusterReadingsTest` (which light when, old and missing readings, values that
mean nothing, the speed's rounding, words, contrast, the check after switching on, the charge), `RoadUseTest` (when it may be there), `MapPaceTest`, `ClusterTripTest`, `ClusterNoVideoTest`,
`TelltalesTest`. Pictures: `ClusterBoardScreensTest` (each layout by day and at night: quiet, driving, guiding, playing, two
warnings, nothing read, the wheel on the right, all at 1920 x 360; without a map, without a song; charging; every light at once; other
sizes and looks; the rectangles). In each it reads every word as it was laid out: none of ours is cut or too small, and every pair of
warnings and every quiet word fits. `StyleRecolorTest` (the map's sizes and colours), `ClusterSettingsScreensTest`, `ClusterScreensTest`.

## Sources

- FMVSS: https://www.ecfr.gov/current/title-49/subtitle-B/chapter-V/part-571 (sections 571.101, .102, .105, .108, .126, .127, .135,
  .138, .141, .208, .305, .305a); the tables of 571.101 as printed: https://www.govinfo.gov/content/pkg/CFR-2024-title49-vol6/pdf/CFR-2024-title49-vol6-sec571-101.pdf
- FMVSS 127, proposal to move its date to 2031 (Docket NHTSA-2026-2476): https://www.federalregister.gov/d/2026-24140
- UN R121 (with Table 1), R48 and R100, English and Japanese side by side: https://www.mlit.go.jp/jidosha/un/UN_R121.pdf,
  https://www.mlit.go.jp/jidosha/un/UN_R048.pdf, https://www.mlit.go.jp/jidosha/un/UN_R100.pdf
- UN R13-H: https://eur-lex.europa.eu/eli/reg/2026/502/oj/eng
- UN R152, as adopted in Australia: https://www.legislation.gov.au/F2021L01518/asmade/2021-11-05/text/original/epub/OEBPS/document_1/document_1.html
- UN R39 and R79, copies of the UNECE texts: https://attachments.priuschat.com/attachment-files/2020/10/195739_R039r2e.pdf,
  https://villanyautosok.hu/wp-content/uploads/2019/05/r079r4e.pdf
- The display's size (9.8 in): CarGurus' 2023 Fisker Ocean page, https://jobs.cargurus.com/research/2023-Fisker-Ocean-c32059
