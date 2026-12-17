# Screen takeover box: plan v0.2 (reviewed)

Status: research and design only, 16 Nov 2026. Nothing has been bought, downloaded or contacted. **UNVERIFIED** marks a guess, or a claim that only one source makes. This is not legal advice; a lawyer and an accredited lab must confirm the EMC, E-mark and liability items. A critical review on the same day corrected parts, costs and fail-safe gaps; the **Review notes** at the end list every change.

This is the "full screen takeover" product you chose. It is **Option 3** in `display-interface-options.md`; Option 4 in that file is "our own small screen". It puts Ocean Live screens, apps and (through a CarPlay adapter whose licensing is still UNVERIFIED) CarPlay / Android Auto on the Ocean's 17.1-inch centre screen. You accepted about +$100-250 per unit and 6-12+ months of work.

Related docs: `display-interface-options.md`, `design-v0.1.md` (the 4-bus nRF9151 device), `ocean-live-device-plan.md`, `spider-port-dlc1.md`.

---

## The short version

- **Switch, never intercept.** The box is a second video source. A normally-closed relay set in a plug-in Y-harness joins the car's computer (ICC) straight to the screen whenever the relay is unpowered. Our picture reaches the screen only while the relay is held on.
- **The car always wins.** The screen goes back to the car in Reverse, on any fault, when the box is unpowered, during boot and during updates. Power loss, the watchdog, the reverse-lamp sense and the hardware "car screen" button drop the relay in hardware. The CAN gear check runs in the supervisor MCU's firmware (never the SoC's), so the reverse-lamp sense is **required**, not optional: it is the firmware-free Reverse path.
- **We never touch the car's video.** We don't decode, record, overlay or re-send the ICC's picture, and we never take part in its encryption. That keeps us out of the car's protected stream. It does not settle every case: if the screen refuses our unencrypted video, or needs a handshake from the ICC, Option 3 stops (Section 11).
- **The biggest unknown is the hand-back.** When we give the screen back, the ICC has to re-start it. If the ICC only does that at its own boot, Architecture B cannot work and Option 3 stops. Phase 2 measures this first.
- **The bypass is not free.** With the box off, the car's video still runs through our relays and two extra connector pairs. If that path breaks, the screen and the camera go black with no software fallback. The harness must be quick to unplug and is tested for vibration (Sections 3 and 11).
- **We start in Park only.** Taking over while driving is unlocked only after measurements on your car show that the camera comes back quickly enough.
- **It costs more than planned.** Corrected parts prices put the box at about $320-650 at 10 units and $190-360 at 100 (Section 8). That is over +$100-250 except at the cheapest corner at 100 units, before one-off costs.
- **Step one costs nothing:** photos and part labels from your own car.

---

## 1. What we know about the screen link, and what we don't

### Known (public sources)

| Fact | Source |
|---|---|
| The ICC (Integrated Cockpit Controller) is a **Harman** unit, model X297, FCC ID 2ACRL-X297, "Infotainment Headunit", granted 4 Jan 2023 | [Owner's manual FCC table](https://fisker-ocean-manual.pages.dev/manual/consumer-information/disclaimers/fcc-and-ised-compliance/), [fcc.report](https://fcc.report/FCC-ID/2ACRL-X297) |
| Harman is also named for the cluster telltales; cluster HW part FM2970100022F, SW FM29703S183G | [NHTSA recall 24V-405](https://static.nhtsa.gov/odi/rcl/2024/RCLRPT-24V405-9624.PDF) |
| The ICC drives both the driver display and the centre screen (one repair-shop source plus a part-number pattern, so treat as likely, not proven) | Repair shop ([softelectronic](https://www.softelectronic.com/item/Επισκευή+Ενσωματωμένου+Ελεγκτή-604.html)) plus the shared FM29703 part family |
| The screen is a separate assembly: 17.1-inch "Revolve" rotating screen from Foxconn, with Sharp panels | [TechCrunch](https://techcrunch.com/2021/11/17/the-all-electric-fisker-ocean-suv-debuts-with-a-rotating-screen-from-foxconn), [CBT News](https://www.cbtnews.com/sharp-to-supply-infotainment-screens-for-fisker-and-why-it-matters/) |
| The ICC-to-screen cables are **HSD** (shielded 4-contact) plugs. Pulse plugs in at the ICC, taps "cable #28" on the ICC connector and taps CAN on spider pins 11-14 | [Pulse install page](https://www.oceanlinkpulse.com/) |
| Spider pins 11/12 and 13/14 are Infotainment and Infotainment-2 CAN | `spider-port-dlc1.md` |
| Fuse RF22 (15 A) = **"ICC/Tbox"**, RF55 (5 A) = "ICC/ECC/TBOX", RF23 (10 A) = "CID/Cluster" | [Manual, cabin fuse box](https://fisker-ocean-manual.pages.dev/manual/maintenance/electrical/cabin-fuse-box/) |
| The Ocean's Magna ADAS/camera computer uses TI FPD-Link III (deserializer hub plus a CSI-2 serializer) and does surround view | [TechInsights teardown](https://www.techinsights.com/ja/node/57199) |
| All camera views (Rear, Rear Wide, surround) appear on the centre screen. Rear View works in D and R | [Manual, cameras](https://fisker-ocean-manual.pages.dev/manual/driving-and-operating/cameras/exterior-cameras/), [surround view](https://fisker-ocean-manual.pages.dev/manual/advanced-driver-assistance-systems-adas/parking-features/2d-3d-surround-view-system/) |
| The screen rotates (portrait "Control" / landscape "Hollywood") only in Park, started from the button bar. The car won't leave Park in Hollywood mode | [Manual, Control and Hollywood modes](https://fisker-ocean-manual.pages.dev/manual/driving-and-operating/central-touchscreen/control-and-hollywood-modes-if-equipped/) |
| A salvaged ICC needs VIN programming with a dealer tool | [JustAnswer](https://www.justanswer.com/electric-vehicles/peknt-replace-icc-controller-fisker-ocean.html) |

### Confirmed by you (16 Nov 2026, from your photos and notes)

| Fact | Notes |
|---|---|
| ICC label: **FM2970300001F**, "ICC SW012" | F is a real variant. The C/D/G numbers below came from resellers only |
| The centre-screen port on the ICC is the **green HSD jack (Code E)** | Same row: royal blue (C), bordeaux (D), black (A) HSD jacks and curry/cream/black FAKRA coax jacks. Leave those alone |
| The car's own screen cable ends in a **water-blue HSD plug (Code Z, universal)** | Plugs into the green jack |
| Pulse's extension cable has a green Code E plug into the ICC, and its other end takes the car's blue plug | Confirms the Y-harness approach and the coding. We don't copy Pulse |
| You know which ICC wire to tap ("#28") and what it carries | Tap it **sense-only** through ≥100 kΩ with a reversible tap (Posi-Tap plus 2 × 100 kΩ at the tap, per `takeover-install-parts.md`). The box never drives it |

Photos and notes: `photos/README.md`.

### UNVERIFIED (best guesses)

- **Link type: probably TI FPD-Link III.** A paid ResearchInChina teardown lists an "FPGA chip and FPD-Link chip" in Fisker's head unit ([listing](https://www.globenewswire.com/fr/news-release/2023/02/23/2614475/0/en/Intelligent-Cockpit-Domain-Control-Unit-DCU-and-Head-Unit-Dismantling-Report-2023-1.html)). HSD is the usual FPD-Link III plug, and the Ocean already uses FPD-Link III for its cameras. GMSL, FPD-Link IV or raw LVDS are not ruled out.
- **Encryption (HDCP): unknown.** TI parts named DS90**UH**… support HDCP and DS90**UB**… do not; TI says that is the only functional difference ([TI E2E](https://e2e.ti.com/support/interface-group/interface/f/interface-forum/1115379/ds90ub948-q1-the-difference-between-ds90uh948-and-ds90ub948)). The stock streaming apps could be a reason for HDCP. Nothing public settles it.
- **ICC processor:** Intel Atom A3960 (Apollo Lake) per a forum reading of FCC photos; an NXP S32K148 is likely the vehicle-interface chip.
- **Screen resolution and native orientation:** not public ("class-leading resolution" only). Most sources say 16:9.
- **Touch path:** probably the touch chip's I2C carried over the link's back channel, because no separate touch harness is mentioned anywhere.
- **Cable count at the ICC:** at least one HSD to the centre screen, one to the cluster and one camera feed in. Maybe two to the centre screen if it is above about 2K.
- **"Cable #28":** probably wake, ignition or display-enable. It must be measured, never assumed. "Cable #28" is Pulse's wording; reading it as **pin 28 of the ICC's main connector** is our interpretation (UNVERIFIED). **Update 16 Nov 2026:** you know which wire it is and what it carries, and you chose to tap it. That is an owner-approved exception to the "plug-in, no cuts" rule: one reversible, sense-only tap (≥100 kΩ, never driven), recorded in the install notes.
- **Screen power:** RF23 is labelled "CID/Cluster". "CID" usually means centre information display, so the screen probably has its own fused 12 V feed and is **not** powered over the video cable (UNVERIFIED). If any link does carry power over coax, the relays must carry that DC too (Section 2).
- **Rear camera timing on the stock car:** unknown. FMVSS 111's own test starts with everything off, opens the driver's door, starts the car and selects R 4-6 s later; the image must then appear within 2.0 s ([49 CFR 571.111 S14.2](https://www.law.cornell.edu/cfr/text/49/571.111)). The box is in bypass at every wake, so the stock car alone handles that cold-start case.
- **Rotation motor control:** probably LIN or CAN from the ICC to the screen assembly.
- **Camera path:** cameras → Magna ADAS computer → FPD-Link → ICC → screen link. So the reverse image exists only in the ICC's output to the screen. Trims without surround view may wire the rear camera straight to the ICC.
- **Driver display size:** 9.8 in (most sources) vs 12.3 in (CleanTechnica). We don't touch it either way.

### Not readable from here

The FCC internal photos for 2ACRL-X297 (fcc.report and fccid.io returned 403), the ResearchInChina and TechInsights reports (paid), and the oceanforums/fiskerati threads (paywall or down). **You can open the FCC exhibits in a normal browser.** If the internal photos are public, the chip markings (UB vs UH) and the HSD header count may be readable there for free.

---

## 2. Recommended architecture: "B, the source switch"

There are two ways to build this. We recommend **B** because it works whatever the link turns out to be, encrypted or not, **provided** the screen shows our unencrypted video without an ICC handshake and the ICC re-starts its screen after hand-back (both UNVERIFIED, both stop conditions).

### Architecture B: source switch (recommended)

```
                       Y-harness (plug-in, no cuts)            Screen assembly
  ICC  ──HSD──►┌──────────────────────────────────────┐──HSD──► (deserializer,
  (Harman)     │  K1/K2: non-latching RF relays,      │         touch chip,
               │  NORMALLY CLOSED  ICC ──► screen     │         backlight)
               │            ▲                         │
               │            │ coil ON only when the   │
               │            │ supervisor allows it    │
               │   NO side: ▼                         │
               │  [our serializer] ◄── video (oLDI/DSI/eDP)
               │        ▲  back channel: touch I2C, INT, panel setup
               └────────┼─────────────────────────────┘
                        │
   ┌────────────────────┴──────────────────────────────────────────┐
   │ Takeover box                                                  │
   │  SoC module (Linux UI + CarPlay/AA host) ──USB── external      │
   │      │  heartbeat                               CarPlay/AA    │
   │      ▼                                          adapter       │
   │  Supervisor MCU ── hardware watchdog ── RELAY COIL GATE ◄─┐   │
   │      ▲            ▲                                       │   │
   │      │            └ listen-only CAN (Infotainment bus):   │   │
   │      │              gear, speed, wake, dimming, rotation  │   │
   │      │              (signals on this bus UNVERIFIED)      │   │
   │      └ reverse-lamp sense (≥100 kΩ, required) ────────────┘   │
   │  Hardware "car screen" button ─ latch ─ coil gate (no MCU)    │
   │  Own fused 12 V feed → front end → buck → load switch          │
   │  Link to the 4-bus device (Section 12)                        │
   └───────────────────────────────────────────────────────────────┘

   Optional: a "dummy sink" deserializer on the ICC side, so the ICC
   still sees a link while we own the screen. We never answer its HDCP.
```

**The dummy sink is doubtful (UNVERIFIED benefit).** It keeps the ICC's serializer locked, but the ICC also talks over the back channel to chips that are not in the dummy sink: the touch chip, the timing controller, the backlight driver and perhaps a screen MCU. Those reads will fail, so the ICC may log faults or reset its display path anyway. It also adds a second relay set and a stub to the car's path. If it is fitted, its video output stays disabled and unconnected, so we still never see the car's picture. Phase 2 decides whether it helps; the default is **no dummy sink**.

**How it behaves:**
- **Relay off** (unpowered, booting, fault, Reverse, asleep): the ICC connects straight to the screen through copper. The box's electronics are out of the path, but the relay contacts, the PCB traces and the harness's extra connector pairs stay in it (risk 16).
- **Relay on:** the screen connects to **our** serializer. We are the screen's video source and the master of its back channel, so we read touch directly.
- **Full-screen swap only.** No overlay, no picture-in-picture, and we never see the car's picture.

**Costs of B:**
- Every switch re-locks the link and re-starts the screen, probably a few hundred ms (UNVERIFIED).
- We have to repeat the screen start-up the ICC does: backlight enable, PWM, GPIOs and deserializer registers over the back channel. That sequence isn't public. We learn it by **passively** logging the screen's own local I2C/GPIO pins, on a salvage screen or yours.
- The ICC loses its screen while we hold it. It may log fault codes, or need time to re-start the screen when it gets it back. This must be tested.
- **The ICC may never re-start the screen without a reboot (UNVERIFIED, blocker if true).** Many head units configure the remote deserializer, timing controller and touch chip once at boot. If the Ocean's ICC does, the screen stays black after hand-back, and so does the camera. Phase 2 tests this before anything else is built.
- **We must give the screen back in the state the ICC left it.** While we hold the screen we may write its deserializer and panel registers. Before hand-back we restore every register we changed to the value the passive log shows the ICC set, so the ICC's own picture is not garbled.
- **A switch mid-transaction can hang the screen's I2C bus.** If the relay moves while the ICC (or we) are part-way through an I2C read, the touch chip can hold SDA low and the ICC loses touch, including climate and defrost. We finish or abort our own transaction, run a standard 9-clock bus recovery, then release. The ICC's own recovery is UNVERIFIED.
- **The screen may expect ongoing traffic, not just a start-up sequence** (keep-alive polls, a screen MCU heartbeat). We must learn and repeat that too. A challenge-response (authentication) in that traffic is a stop condition (Section 11, risk 2).
- Climate, defrost and rotation controls live on that screen, so one tap or a hard button must always give it back.
- **While the relay is off, our serializer's output is disabled** (powered down, not just idle). The relay isolation is only 30-45 dB at link frequencies, so a live serializer on the open contact could leak into the car's link.

### Architecture A: active interposer (only if the link is unencrypted)

ICC → our deserializer → 2:1 video mux (ICC picture or our picture) → our serializer → screen, with the same relay bypass wrapped around the whole box.

- **Gain:** the ICC never loses its link, so switching is quicker.
- **Cost:** an MCU must proxy every I2C transaction and the touch interrupt between the ICC and the real screen, with address translation. EV Play's developer publicly called touch the hardest part ([Rivian Forums](https://rivianforums.com/forum/threads/apple-carplay-android-auto-solution-is-coming-soon-seriously-by-ev-play.38745/post-717070)).
- **Not allowed if the link is HDCP**, because the box would have to terminate the encrypted stream. We will not do that.
- **Decision:** keep A as a later option only, for UB (non-HDCP) links, and only if B's relink time turns out too slow.

### Chosen parts and a fallback for each link type

Prices are rough and UNVERIFIED unless a source is given.

| Link found on the car | Serializer (our video out to the screen) | Extra for A only | Notes |
|---|---|---|---|
| **FPD-Link III (most likely)** | **DS90UB947-Q1** (oLDI in), about $15-25, or **DS90UB941AS-Q1** (dual DSI in), about $38 at 1 and $27 at 100 ([TI](https://www.ti.com/product/DS90UB941AS-Q1), [DigiKey](https://www.digikey.co.uk/en/products/detail/texas-instruments/DS90UB941ASRTDTQ1/10273186)) | DS90UB948-Q1 deserializer, [LCSC C2652229](https://www.lcsc.com/product-detail/C2652229.html), about $15-25 | UB (non-HDCP) parts only. Public datasheets and evaluation kits. The easiest family for a small buyer |
| **FPD-Link IV** (if the screen is high resolution) | **DS90UB983-Q1** (eDP/DP in, up to 4K60) ([TI](https://ti.com/product/DS90UB983-Q1)), about $25-45 | DS90UB988-Q1 ([TI](https://ti.com/product/DS90UB988-Q1)) | Pairs with RK3588S eDP out. **Relay limit:** FPD-Link IV runs at 3.375-13.5 Gbps per channel (TI's figures for the UH983 sibling, [Mouser](https://www.mouser.in/new/texas-instruments/ti-ds90uh983-q1-bridge-serializer/)). Above about 6 Gbps the fundamental passes the ARN relay's specified 6 GHz range, so a high-rate FPD-Link IV link needs a different switch or must be proven on the bench (UNVERIFIED). The UB983 also has a backward-compatible FPD-Link III mode for 720p/1080p ([TI datasheet](https://www.ti.com/document-viewer/DS90UB983-Q1/datasheet/GUID-8EC5F720-72AB-448F-8AB1-549AE3FD3893)) |
| **GMSL2** | A display serializer (DSI- or eDP-input part not yet confirmed: MAX96789 / MAX96755 / MAX96745 are candidates, UNVERIFIED). **Not** MAX96717/96716/9295/9296: those are camera parts | MAX96752 deserializer ([datasheet](https://www.mouser.com/datasheet/2/609/1/max96752-3498194.pdf), [LCSC C3178371](https://www.lcsc.com/product-detail/C3178371.html)) | Many GMSL datasheets need an ADI NDA, and ADI may decline a small buyer. Relays must handle about 3 GHz |
| **Raw LVDS** (least likely over this length) | None. Use 2× TI **TS3DV642-Q1** passive 2:1 switch ([TI](https://www.ti.com/product/TS3DV642-Q1)), about $2-4 each | Same as B | Touch is then probably on separate wires, which is easiest. The TS3DV642 is not a guaranteed pass-through when unpowered, so keep the relays |
| **Encrypted (UH/HDCP) or a proprietary handshake** | B only, if the screen accepts our unencrypted video **as the screen is set up by default or by the ICC** | Not allowed | If the screen won't show anything without the ICC's handshake: **stop Option 3** and fall back to Options 1, 2 and 4. If the screen's deserializer has an "encrypted video only" setting that we would have to switch off, treat that as bypassing link encryption: **stop**, unless a lawyer clears it first. That a UB serializer can drive a UH deserializer with HDCP off is likely but UNVERIFIED |

**Fail-safe relay:** Panasonic **ARN10A4HX** (RN relay, 1 Form C / SPDT, single side stable, SMD, 50 Ω, Au-plated contacts, tape-and-reel suffix "X"), **non-latching**. Panasonic's figures ([product page](https://industry.panasonic.com/ap/en/products/control/relay/device-hi/number/arn10a4hx)):
- 8 GHz is the **maximum**; VSWR and isolation are specified only up to 6 GHz. At 1-2 GHz: VSWR ≤1.15, insertion loss ≤0.12 dB, isolation ≥55 dB. At 3-6 GHz: VSWR ≤1.3, isolation only ≥30 dB.
- Coil 4.5 V, **320 mW** each. Four relays held on draw about 1.3 W, which counts in the heat and power budget.
- −40 to +85 °C; 10^6 operations mechanical.
- **Not shown:** vibration and shock ratings, release time, DC carrying current, and any automotive (AEC) qualification. It is sold as a microwave/test relay. Its use in a car is UNVERIFIED and must pass our own vibration and thermal-cycle tests (Phase 2).
- Price about $8-15 each (UNVERIFIED; [IBS listing](https://www.ibselectronics.com/part/panasonic/arn10a4hx/1614850/), also listed by [JLCPCB](https://jlcpcb.com/partdetail/PANASONIC-ARN10A4HX/C5588910)).

How many:
- **Coax link:** one relay per coax. This is the relay's natural fit (50 Ω single-ended).
- **Twisted pair (STP, 100 Ω differential):** two relays per pair. Two separate 50 Ω relays add skew and impedance steps to a differential pair; the margin is UNVERIFIED.
- A dual-link screen doubles the count. A dummy sink, if ever fitted, doubles it again.

Rules:
- **No latching relays**: one could stick in "box" with no power.
- **No MEMS or solid-state RF switches** as the safety element (for example ADGM1004): they open when unpowered.
- **If a link carries power over coax**, the relay contacts carry that DC too. Panasonic gives no DC carrying-current figure for this part, so check it before relying on it (UNVERIFIED).
- Signal integrity and contact life under vibration are UNVERIFIED. FPD-Link III runs at up to about 3.4 Gbps per lane (fundamental about 1.7 GHz, inside the relay's best band; [TI UH947 datasheet](https://www.ti.com/document-viewer/lit/html/SNLS455A/high-speed-forward-channel-data-transfer-snls4529312)). Validate against the link's loss budget; for GMSL use the [GMSL2 channel spec](https://www-cce.cldnet.analog.com/media/en/technical-documentation/user-guides/gmsl2-channel-specification-user-guide.pdf).

---

## 3. Fail-safe and reverse-camera design

### Rules we design to

- **US FMVSS 111** ([49 CFR 571.111](https://www.law.cornell.edu/cfr/text/49/571.111)):
  - The rear image must appear within **2.0 s** of starting a backing event (S5.5.3).
  - It must not linger afterwards (S5.5.4).
  - It must stay up until the driver changes the view or leaves R (S5.5.5).
  - Each backing event starts in the default view (S5.5.6).
  - A backing event ends, at the maker's choice, at 10 mph forward, 10 m forward, or 10 s of continuous forward motion (S4). Its test (S14.2) starts from everything powered off.
- **EU UN R158:** default to the rear view and a recognisable fault. The **2.0 s figure for R158 is UNVERIFIED**: a search did not find it in the regulation text ([EUR-Lex](https://eur-lex.europa.eu/eli/reg/2021/828/oj/eng)). We design to 2.0 s anyway because FMVSS 111 requires it.
- **US "make inoperative"** ([49 USC 30122](https://www.law.cornell.edu/uscode/text/49/30122)): binds manufacturers, distributors, dealers and repair businesses, including commercial installers.

### Hardware hand-back

"Hardware" here means: power loss, the watchdog one-shot, the reverse-lamp sense and the hardware button drop the relay without any firmware. The CAN gear check needs the supervisor MCU's firmware to decode a frame, so it is a second, firmware path, independent of the SoC. That is why the reverse-lamp sense is **required**.

The relay coil is powered only when **all** of these are true:
1. **Box power is good:** supply above 9 V, with hysteresis (on at 9.5 V, off at 9.0 V), so a sagging supply cannot make the relay chatter.
2. **The watchdog is being fed.** A retriggerable hardware one-shot (74LVC1G123 class) times out in **≤50 ms**. The MCU kicks it from its main loop with a software-toggled GPIO, never from a timer or PWM peripheral (those keep toggling after the CPU hangs). It kicks only while all of these hold:
   - the SoC passes a **challenge-response heartbeat**: the MCU sends a fresh number, and the UI process answers with it plus its display frame counter. A toggling GPIO is not enough, because a kernel timer can keep it going while the UI is hung;
   - our serializer reports lock;
   - a fresh gear frame (≤200 ms old) shows a gear the current mode allows, and it is not R.
3. **The user chose our screen**, and the **hardware button latch is clear**. The "car screen" button opens the coil path directly through a latch, without the MCU. The MCU can clear the latch only on a later, separate user request in P.
4. **The reverse-lamp sense is not active.** This input drops the coil through logic, with no firmware involved.

**Coil driver:** two switches in series, a high-side switch fed by the hardware AND of 1, 2 and 4, and a low-side switch driven by the MCU. One shorted MOSFET (MOSFETs usually fail short) therefore cannot hold the relay on. The MCU reads back the coil current. If current flows when it should not, it opens its own switch, latches a fault, and refuses takeovers until the box is serviced.

**Defaults:** every gate input has a pull-down, so the coil stays off while the rails ramp, during reset, and while the MCU is in its bootloader.

**Self-test before the first takeover of each wake, with the coil still off** (we never pull the relay in just to test it): the MCU reads back the hardware AND output and the high-side driver's gate while it toggles its own inputs (one-shot kick, low-side enable), checks that the reverse-sense and button inputs read inactive, and checks that no coil current flows. The reverse-lamp gate itself is proven at every real R by the agreement check below. If any check fails, the box stays in bypass for that drive.

The SoC can never drive the coil itself.

### Hand-back triggers

| Trigger | Limit |
|---|---|
| Reverse-lamp sense active | relay drops within **≤50 ms** (hardware) |
| Gear R seen on the box's own listen-only CAN | relay drops ≤50 ms after the **first frame** showing R. The gear frame's period is UNVERIFIED; at a 100 ms period the worst case from the shift is about 150 ms |
| Gear frame stale, or CAN silent | >200 ms |
| SoC heartbeat (challenge-response) lost | >200 ms |
| Supervisor MCU hang, reset or brown-out | ≤50 ms (one-shot runs out) |
| Our own video frozen (the frame counter in the heartbeat stops) | >500 ms |
| Serializer lost lock, supply <9 V, over-temperature | immediately |
| Hardware button | immediately (hardware) |
| Soft key | immediately (through the MCU) |
| Car leaves its "driver present / ON" power mode, or starts its sleep sequence, or locks (CAN signals UNVERIFIED) | immediately, **before** the bus goes quiet, so the ICC shuts the screen down its normal way |
| The two Reverse sources disagree (one shows R, the other doesn't), or the wake self-test fails | hand back and **disable takeover until the next wake** |
| Boot, shutdown, firmware update (SoC or MCU) | always in bypass (updates only in P) |
| Car shows parking sensors, surround view or alerts on its own (CAN IDs UNVERIFIED) | immediately |

**After any fault hand-back** (anything except the user's own choice), there is no automatic re-takeover until the next wake. After **any** hand-back, there is a minimum wait (proposal 10 s, judgement) before the next takeover, so we never take the screen while the ICC may still be re-starting it.

**Reverse detection uses two independent sources (OR):**
- the box's own listen-only CAN gear signal, decoded by the supervisor MCU, independent of the SoC and of the 4-bus device;
- a **required** high-impedance reverse-lamp sense, wired into the coil gate. The lamp feed may be PWM-driven or pulsed for bulb checks (UNVERIFIED), so the input is filtered to catch R within 50 ms; a false "R" only causes a harmless hand-back. Where the wire can be reached without cutting is UNVERIFIED (Section 10). If no reachable lamp feed exists, Park-only mode stays the only mode.
- **Latent-fault check:** every time the driver selects R, both sources must agree. A source that stays silent through a real R (seen by the other) disables takeover until serviced.
- **Gear decode check:** the gear signal is validated against at least 200 shifts in Phase 0 before any takeover, and cross-checked against wheel speed (and, when fitted, the 4-bus device). A wrong decode would mean we never see R on CAN.

### Failure cases checked

| Case | What happens | Camera reaches the screen? |
|---|---|---|
| Box loses power (fuse, wiring) | Coil de-energises in a few ms; relay returns to the car | Yes, after the ICC re-starts the screen (time UNVERIFIED, Phase 2) |
| Box loses its ground | Box current may find a path through the HSD shields and keep running. Ground-loss detection (the MCU compares box ground with the CAN and HSD shield reference, UNVERIFIED method) drops the relay | Yes, if detection works; otherwise only on R. Phase 4 test |
| SoC kernel crash | Heartbeat stops; relay drops in ≤200 ms | Yes |
| SoC UI hung, kernel alive | Challenge-response fails; relay drops in ≤200 ms | Yes |
| Supervisor MCU crash or reset | One-shot runs out in ≤50 ms | Yes |
| MCU firmware update | Bootloader can't kick the one-shot; relay stays off | Yes |
| Coil MOSFET shorted | Second series switch drops the coil; fault latched | Yes |
| Relay NC contact fails open, connector works loose, cracked joint in the bypass | **Car's screen goes black even with the box off** | **No.** No software fix. Mitigation: vibration and thermal-cycle tests, gold contacts, screened can, and a stock-cable restore that takes minutes (Section 11, risk 16) |
| Reverse while the box boots | Relay was never on | Yes, stock timing |
| Reverse while the car (ICC) boots | Box is in bypass at every wake | Yes, stock timing |
| Reverse during a takeover (relay pulling in) | Gate drops; relay returns in ms | Yes, after ICC re-start |
| Reverse while the ICC is still re-starting after a previous hand-back | Minimum wait between takeovers prevents this from being our doing; the remaining ICC re-start time adds to the camera time | Yes, delayed: Phase 2 measures the worst case |
| CAN tap unplugged or bus disturbed | Gear frame stale → hand back; reverse-lamp path still works | Yes |
| Wrong gear decode | Lamp sense and agreement check catch it at the first R | Yes, via lamp |
| Supply hovering near 9 V | Hysteresis stops chatter; a fault hand-back blocks re-takeover until next wake | Yes |

### Timing targets

- **By law:** from selecting R to a full camera image, ≤2.0 s.
- **Our target:** ≤1.5 s, and no more than 300 ms slower than the stock car.
- **What dominates:** the relay drops in milliseconds. The R-to-camera time is set by how long the ICC takes to re-start the screen after hand-back, which is unknown.
- **Proof:** at least 200 shifts on your car, in summer and winter, with the box fully loaded. Repeat a shorter run (50 shifts) after every SoC or MCU firmware update, and after any ICC software update from OV Loop.

### Operating modes

- **Park-only mode (ships first):** the box may hold the screen only in P, with wheel speed zero from a second CAN message as a cross-check.
  - Hand back at once on brake press or on any selector move out of P. Brake is probably needed to shift (UNVERIFIED), which gives a head start.
- **Prototype safety (Phases 2-3):** while the prototype harness is in your car, don't drive on public roads until the relay-off path has passed its signal and vibration checks. Keep the stock cable routing and a printed restore procedure in the car.
- **Driving mode (unlocked later):** allowed only once the hand-back timing passes the target on your car.
  - Even then, never take the screen back automatically after a backing event.
  - Reclaim only on a user action, and only in P, or in D above 16 km/h at least 10 s after leaving R.

### Never

- Never show anything that looks like a camera image, and never a frozen frame.
- Never change which view the car defaults to.
- Never hide the car's own "camera unavailable" message: it reaches the screen through the bypass.

### Driver distraction (product rules)

- Video, games, web, long text and typing are allowed **only in P**, confirmed by a fresh gear frame (≤500 ms old). Unknown gear counts as driving. This follows the [NHTSA guidelines](https://www.govinfo.gov/content/pkg/FR-2013-04-26/html/2013-09883.htm) and [California VC 27602](https://law.justia.com/codes/california/code-veh/division-12/chapter-5/article-5/section-27602).
- On leaving P, video becomes a still card within 500 ms. Audio may continue.
- While driving: Ocean Live data screens, 2D maps, media controls, and CarPlay/AA in their own driving modes. No task needs more than 12 s total or glances over 2 s.
- **One action always returns the car's screen:** a hardware button plus a soft key that is always visible. This keeps climate and defrost reachable. Windscreen defrost/demist is a regulated function (FMVSS 103 in the US, UNVERIFIED for its exact wording on controls); if its only control is on this screen, the hardware button is not optional.
- **Warnings that only appear on the centre screen** (ADAS alerts, EU driver-assistance messages, "camera unavailable", eCall/SOS status) are hidden while we hold the screen. Phase 0 must list which warnings appear only there and find a CAN signal for each, or the box hands back whenever any of them could be active (UNVERIFIED list).
- Follow the car's day/night dimming. Never cover car chimes.
- On every wake, show the car's own screen first and ask before taking over.

---

## 4. Touch handling

- **Probable path (UNVERIFIED):** the touch chip sits on the screen deserializer's local I2C, with its interrupt sent as a link GPIO. The ICC reads it over the back channel.
- **Identify it** from the chip marking, and by passively logging that I2C bus on a salvage screen or yours. No security bypass is involved.

**In Architecture B:**
- When the relay is on, our serializer is the link master. The supervisor MCU reads the touch chip through the back channel.
  - **MCU class: STM32G0B1 or similar**, with a CAN FD controller that has a bus-monitoring (no-ACK) mode and a USB device port for HID. **Not RP2040:** it has no CAN controller, and its deep-sleep current is about 180 µA typical ([Raspberry Pi app note](https://pip.raspberrypi.org/categories/685-whitepapers-app-notes/documents/RP-004339-WP/Power-switching-RP2040-for-low-standby-current-applications.pdf)), far over the sleep budget if it were ever left powered.
- It sends touches to the SoC as **USB HID multitouch**, which Linux supports natively. It applies a rotate transform when the screen is portrait vs landscape, following rotation state from CAN.
- We do not reconfigure the touch chip. If we must change a setting, we restore it before hand-back (Section 2), and we leave its I2C bus idle and recovered.
- When the relay is off, we are physically disconnected and the ICC owns touch as normal.

**If touch turns out to be on separate wires** (CAN, USB or I2C pins in the connector), that's easier: switch those wires with the same relay set.

**The button bar under the screen** stays with the car. Holding its rotate button is the car's job. **The box never commands rotation**; it only follows it.

**Getting out:** a long-press corner gesture, a hard button, and the automatic hand-backs in Section 3.

---

## 5. UI and SoC software stack

| Choice | Pick | Why |
|---|---|---|
| SoC, screen ≤1080p (best support) | **NXP i.MX 8M Plus Quad** module, 4 GB. Toradex Verdin store price $154.40 at 1-99 (the "from $51.90" on Toradex's page is a volume headline, not this configuration) ([Toradex](https://toradex.com/computer-on-modules/verdin-arm-family/nxp-imx-8m-plus)); Olimex iMX8MP-SOM-4GB-IND €156 at 1, €149.76 at 100 ([Olimex](https://www.olimex.com/Products/SOM/NXP-iMX8/iMX8MP-SOM-4GB-IND/open-source-hardware)) | Dual LVDS, DSI, mainline Linux, industrial grade (not AEC-Q100), long support. **Must be the Quad, not the QuadLite:** Toradex lists the QuadLite without a VPU, and CarPlay needs hardware H.264 decode |
| Cheaper alternative (cost pick) | Rockchip RK3566/RK3568 module, 4 GB, about $40-90 (UNVERIFIED) | LVDS/DSI/eDP, hardware H.264. Weaker long-term support and mainline status |
| SoC, screen above 1080p | **RK3588S** module (Radxa CM5 / Orange Pi CM5, about $80-130, UNVERIFIED) | eDP straight into DS90UB983. Uses more power (about 5-10 W, UNVERIFIED) |
| Not chosen | Allwinner T527 | Weakest mainline support, no AEC-Q100 statement |

The final SoC choice waits on the screen's resolution and the link's input type (oLDI, DSI or eDP).

**Software:**
- **OS:** Linux built with Yocto or Buildroot. A read-only root filesystem with an overlay, so a sudden power cut can't corrupt it.
- **UI:** native and fast, built with Slint or Qt. Screens: Ocean Live live data, trip and charging, and 12 V health from the 4-bus device. Portrait and landscape layouts follow the car's rotation.
- **UI licence is not free here.** Slint's royalty-free licence excludes embedded systems; an embedded product needs Slint's paid commercial licence (per-device royalties) or GPLv3 ([Slint licence text](https://unpkg.com/slint-ui@1.17.1/LICENSE.md)). Qt is LGPLv3 or paid commercial. Fees are UNVERIFIED; ask for quotes before Phase 4.
- **GPLv3 / LGPLv3 vs signed images.** For a consumer product, GPLv3 requires us to hand owners the "Installation Information" (including signing keys or an unlock method) needed to install modified versions ([FOSSA summary](https://fossa.com/blog/complying-gpl-v3s-user-product-clause/)). That clashes with locked, signed SoC images. Our answer: **all safety functions live in the supervisor MCU** (our own non-GPL firmware, signed, wired-update only). The SoC image can then be owner-replaceable without touching safety, because the hardware fail-safe does not trust the SoC. Lawyer to confirm (UNVERIFIED). Yocto can also exclude GPLv3 packages.
- **CarPlay/AA host process:** see Section 6.
- **Apps:** an Android (AOSP) build would allow sideloaded apps but has no Play Store without Google licensing, and it boots in about 20-35 s (UNVERIFIED). Linux first; consider Android later.
- **Boot:** aim for 3-8 s to UI (UNVERIFIED). Slow boot is not a safety issue because the relay stays on the car until we are ready.
- **Screen timing:** match the screen's exact timing, colour depth and dual-link mapping. In B we copy what the passive I2C log shows the ICC setting up.
- **Updates:** only in P, with the box in bypass. Signed images, with A/B partitions so a bad update falls back. OTA must be treated as a liability and cybersecurity item (EU Cyber Resilience Act).
  - **Supervisor MCU firmware** (the safety part) is updated by wired service only in v1, never over the air. While it is in its bootloader, the coil cannot be energised (Section 3).
  - **Internet path:** the box has no modem. Updates and cloud data come through the 4-bus device's private link (Section 12) or a phone hotspot, which needs a Wi-Fi radio in the box (a Wi-Fi module variant, plus RED radio rules). The CarPlay adapter's Wi-Fi is a private link to the phone and gives the box no internet.

---

## 6. CarPlay / Android Auto route and licensing

- **Our own Apple MFi certification: not realistic.** It needs company enrolment, an Apple authentication chip per unit, per-unit fees and Apple certification ([MFi](https://mfi.apple.com/en/how-it-works)). A retrofit box driving a car's own screen doesn't fit a documented category. Expect 12+ months and an uncertain result.
- **Android Auto head-unit certification:** Google-partner only, so not open to us.
- **Realistic route: an adapter on USB.** Calling it "licensed" was too strong:
  - A Carlinkit **CPC200-CCPA** class unit handles the phone side, including an Apple authentication chip. It is the same unit OV Loop uses, per `display-interface-options.md`. It sends H.264 video and audio to our SoC over USB.
  - **Carlinkit's MFi status is UNVERIFIED.** Seller listings quote MFi numbers for some Carlinkit models ([example listing](https://carlinkitcarplay.com/products/carlinkit-wireless-adapter-for-factory-carplay)), but no Apple record was found. Whether its Android Auto side is licensed by Google is also UNVERIFIED.
  - **The USB protocol is undocumented.** Open-source hosts work from reverse-engineering it for interoperability. A Carlinkit firmware update can break our host at any time.
  - Our host software decodes that video and draws it full-screen, with touch sent back.
  - **Open-source hosts:**
    - [LIVI](https://github.com/f-io/LIVI) (Rust/Slint) is GPL-3.0-or-later. If we ship code derived from it, the whole program it is part of must be released under GPL-3.0 (not just the copied part), with the Installation Information duty from Section 5. Keeping the CarPlay host a separate process with its own source release limits what that covers (lawyer to confirm).
    - node-carplay is archived.
  - **Licence gap:** whether Carlinkit's terms allow building its adapter (or its OEM module, [Alibaba listing](https://www.alibaba.co.uk/product-detail/Oem-Odm-Carlinkit-Module-Mini-Ultra4_1601757563060.html)) into a product we resell is **UNVERIFIED**. We need a written agreement before launch. **No contact has been made**; that is your call.
  - **Fallback if no agreement:** sell the box without the adapter and support an adapter the owner buys separately, as OV Loop does outside the US.
- **Cost:** about $30-60 per unit if bundled (UNVERIFIED).
- **The adapter's radio inside a metal box:** the adapter talks to the phone over Wi-Fi and Bluetooth. Inside an aluminium enclosure it will not reach the phone. Mount it outside the enclosure on a short USB lead, or give the enclosure a plastic window.
- **Audio is unsolved (blocker for CarPlay/AA, not for the rest of the box).** With the adapter on our box, CarPlay sends its audio (media, navigation prompts, Siri, calls) to **our** SoC, not to the car. Options, all UNVERIFIED:
  - (a) The box acts as a Bluetooth phone to the car (audio streaming plus hands-free, which also brings the car's microphone). Needs a Bluetooth radio in the box (a certified module) and pairing with the car.
  - (b) The box plays audio into the ICC's console USB port as a USB audio device. Whether the ICC accepts that is unknown.
  - (c) No CarPlay audio. That makes calls and navigation prompts unusable.
  - We still never wire into the car's audio system.

---

## 7. Power and sleep

**Power feed: our own, never Pulse's method.** Pulse moves fuse RF22 into its own cable. RF22 is **"ICC/Tbox"**, so that puts the telematics box (and possibly EU eCall, UNVERIFIED) in series with an aftermarket harness.
- **We never sit in series with RF22, RF55 or RF23**, and never use add-a-fuse taps on those slots.
- Use a spare slot or a protected distribution point, with an inline fuse near the source, about 3-5 A (UNVERIFIED). Which slot is UNVERIFIED and comes from the fuse-box photos (Section 10).
- **Prefer a switched slot** (live only while the car is awake or ON) if one exists. Then the box draws **zero** while the car sleeps, and needs no always-on part at all. Loss of power is already safe (the relay drops), the read-only root filesystem survives it, and a small hold-up capacitor gives the SoC a few seconds to stop cleanly. Which slots are switched can't be told from photos; a meter check comes later, in Phase 0 (UNVERIFIED).
- An always-on slot is the fallback, with the sleep design below.
- Our fuse must blow before any car fuse.

**Front end:**
- reverse-polarity FET
- SMCJ28CA TVS (as in design-v0.1)
- PTC or fuse
- automotive 12 V → 5 V buck at about 3-4 A (LMR33640 / LM5141 class), sized with headroom
- a load switch that cuts the SoC, serializer and adapter completely

It must run at 9-16 V and survive ISO 7637-2 pulses and a 24 V jump-start for 60 s.

**Always-on part (always-on feed only; the only thing alive while the car sleeps):**
- one CAN transceiver with bus-wake and an **INH** output (TJA1043 / TCAN1043 class), **listen-only, with no TX connection fitted** and TXD tied recessive. TJA1043: VCC current 0.75 µA typ / 2 µA max in Sleep, INH left floating in Sleep ([NXP datasheet](https://www.nxp.com/docs/en/data-sheet/TJA1043.pdf)); its battery-pin current in Sleep was not checked (UNVERIFIED, likely the largest term).
- INH switches on the regulator for the MCU. **The MCU is unpowered while the car sleeps**, not in stop mode, so its sleep current and its firmware bugs can't add to the draw.
- the input protection, with leakage measured hot (as in design-v0.1, test 1c).

**Sleep sequence:**
1. The car's own CAN traffic wakes the transceiver; INH powers **only the supervisor MCU**.
2. The MCU listens. It enables the SoC rail **only** when a CAN signal shows the car in its "driver present / ON" power mode (signal UNVERIFIED, Phase 0). Brief network wakes (telematics check-ins, OV Loop remote commands, 12 V top-up charging, OTA) and charging sessions do **not** boot the SoC: the MCU sends the transceiver back to Sleep and INH turns itself off. The AWAKE line from the 4-bus device (Section 12) can wake the MCU, but never boots the SoC on its own.
3. The SoC boots while the relay stays on the car.
4. When the car leaves ON, locks, or starts its sleep sequence (CAN signals UNVERIFIED) → **relay drops at once**, the SoC shuts down cleanly within ≤30 s, then the load switch opens. CAN silent for ≥5 s is the backstop. (The earlier "ICC link down" trigger is removed: with the relay off, B cannot see the ICC's link.)
5. The MCU puts the transceiver into Sleep; INH floats; the regulator turns off.
6. Nothing retries in a loop. Nothing ever wakes the car or asserts a wake line. "Cable #28" is tapped **sense-only** (owner decision, Section 1): ≥100 kΩ at the tap, read by the box, never driven or grounded, and an open lead reads as "relay off".

**The CAN tap is a stub on the bus the ICC uses.** The box sits near the ICC; DLC1 is under the dash left of the steering wheel. The wire between them is an unterminated stub on the Infotainment bus, which probably carries the gear and camera signals the ICC needs. Classic CAN at 500 kbit/s tolerates a few metres of stub; CAN FD at 2 Mbit/s and above needs far less (rule-of-thumb figures range from about 1.5 m down to 0.3 m) ([HMS](https://hms-networks.com/support/tech-support/kb-articles/6845465781010-What-is-the-maximum-length-of-a-stub-line-in-my-CAN-network-), [TI E2E](https://e2e.ti.com/support/interface-group/interface/f/interface-forum/794929/tcan1043hg-q1-calculation-cable-length-and-stub-limitation-for-can-fd-at-2mbps)). The Infotainment bus bit rate and FD use are UNVERIFIED. So:
- If the bus is classic 500 kbit/s: a stub of up to about 1 m is the plan, checked for error frames in Phase 2.
- Otherwise: a small listen-only "CAN pod" (transceiver + MCU) sits at DLC1 and sends gear and power mode to the box over its own private wire. It still counts as the box's own source, independent of the SoC and the 4-bus device.
- DLC1 is already used by the 4-bus device's harness, so the box needs a DLC1 pass-through. The DLC1 mating plug is not identified yet (design-v0.1 open cost).

**Targets:**
- **Asleep (always-on feed):** box total ≤50 µA (UNVERIFIED until measured). The 4-bus device averages about 20-55 µA at its default settings (floor 13-15 µA, design-v0.1 Section 5.4), so everything of ours together is about **70-105 µA average**, not ≤70 µA. With a switched feed the box adds zero. Relay coils draw zero while asleep. No suspend-to-RAM.
- **Awake:** about 10-15 W (about 1-1.3 A at 12 V) with the adapter, plus about 1.3 W for four relay coils while we hold the screen.
- **Runs only while someone uses the car.** Charging, remote climate and long OTA sessions keep the car's CAN busy for hours; the box stays off through them (step 2).
- **Proof:** on 3 nights, the car falls asleep at the same time as without the box (±1 min), and sleep current stays within budget. Also: one charging session and one OV Loop remote command, confirming the SoC stays off.

---

## 8. BOM estimates (USD per unit, all UNVERIFIED)

Corrected in review: the i.MX 8M Plus module price was 2-3× too low, the custom HSD harness and the carrier board were optimistic, and several items were missing (CAN lead or pod, hardware button, test and packaging).

### Common parts

| Item | @10 | @100 |
|---|---|---|
| SoC module, **RK3566/RK3568 4 GB** (cost pick, UNVERIFIED) | 45-90 | 40-75 |
| Carrier PCB, 6-8 layer, controlled impedance, assembled | 80-150 | 30-50 |
| Power front end + buck + load switch (+ hold-up cap if on a switched feed) | 8 | 5 |
| Supervisor MCU + one-shot + two-switch coil driver with current sense + CAN transceiver with INH + reverse-lamp sense | 8 | 5 |
| HSD PCB jacks (4-6) | 16-36 | 10-24 |
| HSD Y-harness, custom, low volume (male/female pass-through, coded to match the car) | 60-150 | 35-70 |
| CAN lead with DLC1 pass-through, or a CAN pod at DLC1 (DLC1 plug not identified) | 10-25 | 6-15 |
| Hardware "car screen" button and lead | 5-10 | 3-6 |
| Own-feed fuse holder and lead | 5 | 3 |
| Aluminium enclosure (adapter mounted outside, or a plastic window) | 25-35 | 12-18 |
| End-of-line test, programming, packaging, install guide | 15-30 | 8-15 |
| **Common subtotal, no adapter** | **~$277-547** | **~$157-286** |
| i.MX 8M Plus Quad 4 GB instead of RK356x ($147-177 at 1-99 Toradex; €150 at 100 Olimex) | +90-110 | +85-100 |
| RK3588S instead (screen above 1080p, UNVERIFIED) | +40 | +35 |
| CarPlay/AA adapter, bundled (needs a Carlinkit agreement) | +50 | +35 |
| Bluetooth module for CarPlay audio, if option (a) in Section 6 | +5-15 | +3-10 |

### Link-specific parts (Architecture B)

| Link | @10 | @100 |
|---|---|---|
| FPD-Link III: serializer + 2-4 relays | +45-100 | +35-75 |
| Dummy sink, if Phase 2 shows it helps (DS90UB948 + 2-4 more relays) | +30-80 | +25-60 |
| FPD-Link IV: DS90UB983 + relays (relay fit UNVERIFIED above about 6 Gbps) | +60-110 | +50-90 |
| GMSL2: display serializer + relays (NDA) | +40-90 | +30-70 |
| Raw LVDS: 2× TS3DV642 + more relay poles | +50-90 | +40-70 |

Architecture A adds about $25-50 more per unit on top of B.

### Totals and fit with your budget

Parts only, FPD-Link III, no dummy sink, no adapter (all UNVERIFIED):

| Configuration | @10 | @100 |
|---|---|---|
| RK356x (cheapest) | **~$320-650** | **~$190-360** |
| i.MX 8M Plus Quad | ~$410-760 | ~$275-460 |
| Add the bundled adapter | +$50 | +$35 |

- At 10 units it is well over +$100-250.
- At 100 units only the cheapest corner (RK356x, FPD-Link III, simple harness, adapter sold separately) reaches the top of the range, and the typical case is over it.
- **One-off costs are not in these figures.** Spread over 100 units they add very roughly **$350-1,100 per unit** (estimate below, UNVERIFIED). Pulse sells at about €544 (`display-interface-options.md`); a price in that region is more realistic than +$100-250.

### One-off costs (not in the unit price)

All rough and UNVERIFIED; together very roughly $35k-110k.
- 2-3 serializer/deserializer evaluation kits, about $300-1,000 each.
- A salvage ICC and screen for the bench, about $1k-3k. Candidate ICC part numbers are FM2970300001C/D/G (resellers, UNVERIFIED). A salvage ICC needs VIN programming.
- HSD harness samples and tooling, about $2k-5k.
- CISPR 25 pre-scans, about $3k-8k.
- **UN R10 E-mark with immunity testing**, about €15k-40k. The box is very likely an "immunity-related" ESA (it can hide the rear camera and it connects to a vehicle data bus), so it needs full R10 type approval with ISO 11452 immunity tests, not emissions only ([VCA guide](https://www.vehicle-certification-agency.gov.uk/download-publication/4513/Type-Approval-for-Electro-Magnetic-Compatibility%20(1)/)). The earlier €8k-20k was for an emissions-led case.
- RED/CE and FCC for any radio in the box (Bluetooth for audio, Wi-Fi for updates).
- UI toolkit licence (Slint or Qt commercial) unless the SoC image goes GPLv3 (Section 5).
- Product-liability insurance, likely above the plan's $500-3,000/yr.
- Possibly an ADI NDA, a Carlinkit agreement, and a lawyer's review (about $5k-20k).

---

## 9. Phases and milestones

| Phase | What | Milestone / gate | Rough time |
|---|---|---|---|
| **0. Car look and listen** | Section 10 photos and labels; FCC exhibits in a browser; listen-only CAN capture on the **Infotainment** bus (gear, speed, brake, power mode, sleep sequence, dimming, rotation, park sensors, which warnings show only on the centre screen, bit rate and FD use). The 4-bus device is not built yet and has no Infotainment channel, so this needs the Stage 1 dev kit from `ocean-live-device-plan.md` (buying it is your call) with a harness on DLC1 11/12; stock reverse-to-image timing (50 shifts); sleep-current baseline; meter check of which spare fuse slots are switched | **Gate 0:** link family and UB/UH known; gear, power-mode and sleep signals found and the gear decode holds over 200 shifts. If HDCP-only or a proprietary handshake → stop Option 3, go to Options 1/2/4 | 2-6 weeks |
| **1. Bench prototype** | Matching TI (or ADI) evaluation kit + SoC dev board driving a **salvage** screen on the bench. Passive I2C log of the ICC starting that screen (on a salvage ICC + screen pair). Touch read through the back channel | **Gate 1:** our own picture and touch working on a real Ocean screen, started without the ICC | 2-4 months |
| **2. Relay-only harness** | The Y-harness with the relays and supervisor only (no SoC video yet), on your car, parked. **First test: does the ICC re-show its screen after the link is cut and restored, without a reboot?** Then measure added signal loss, the ICC's relink time after a simulated hand-back (200+ cycles), fault codes, the camera time in R, I2C/touch recovery, error frames on the Infotainment bus from our CAN stub, and bypass integrity under vibration and thermal cycling. Decide on the dummy sink | **Gate 2:** the ICC re-shows its screen every time without a reboot (if not → **stop Option 3**); stock behaviour unchanged with the relay off; hand-back time measured. This decides Park-only vs driving mode | 1-2 months |
| **3. Switch harness + box prototype** | Phase 1 boards plus the Phase 2 harness in your car, Park-only. 200+ shift test. 3-night sleep test, plus a charging session and an OV Loop remote command with the SoC staying off. Distraction lock-outs. Fault-injection of every row in the Section 3 failure table | **Gate 3:** all Section 3 triggers and failure cases pass; sleep and wake match stock | 2-3 months |
| **4. Custom board** | One carrier PCB: power, supervisor, CAN-wake, serializer, relays in a screened can, HSD jacks; SoC module socketed. CISPR 25 pre-scan **and an ISO 11452 immunity pre-scan**. ISO 16750-3 vibration on the harness and relays | **Gate 4:** pre-scans pass Class 5 and the immunity levels; FMEA and hazard analysis done | 3-4 months |
| **5. Certification and small run** | E-mark/R10, CE/RED, FCC as needed; install guide; serial traceability; recall plan; insurance; adapter licence in writing | Ship 10 units to owners willing to try it | 2-4 months |

Total: about 12-20 months, and longer if GMSL or an NDA is involved. That figure does not include solving CarPlay audio, licence negotiations or a full R10 immunity approval; with those, 15-24 months is more likely (UNVERIFIED).

---

## 10. Look at and photograph on your car first

Nothing here cuts, probes or powers anything.

**Before unplugging anything**, disconnect the 12 V battery as the manual describes, and wait the time it states. **Never unplug anything near the ICC or screen with the car awake.** Don't touch yellow (airbag/SRS) connectors or wiring behind the dash trim, and follow the manual's SRS precautions. Reconnect, then check that the car wakes and sleeps normally afterwards.

**No unplugging needed:**
1. **Fuse box:** photograph the cabin fuse-box label and the RF22, RF55 and RF23 slots, plus any **empty** slots. This is to choose our own feed. Photos can't show whether a slot is switched or always live; that is a later meter check.
2. **Spider port / DLC1:** photograph the connector face and its pin numbers. Check that pins 11-14 match `spider-port-dlc1.md`.
3. **Screen assembly:** photograph any label on the back or underside of the screen, especially in Hollywood mode where more may show. Write down part numbers, the "Foxconn"/"Sharp" text and the date code.
4. **Rotation timing:** video the screen rotating both ways (Park only, using the button bar). It helps match CAN messages later.
5. **Reverse timing (stock):** video from moving into R until the camera image is full, 10+ times (50 in Phase 0). Note whether R opens the rear view by itself. Note whether there are physical defrost or hazard buttons. Also note any warnings that pop up only on the centre screen while driving.
   - **Reverse-lamp wiring:** where could a reverse-lamp feed be reached without cutting (a tail-lamp connector with a plug-in tap, or a body-controller connector)? Photos only. This decides whether the required firmware-free Reverse path exists.
6. **Driver display:** measure its diagonal to settle 9.8 in vs 12.3 in.

**Trim off, battery disconnected, ICC plugs still connected:**

7. **ICC location and label:** photograph the ICC housing label. We want the Harman model (X297), the FM29703… part number, the HW/SW versions and the date.
8. **HSD plugs at the ICC:** count them. For each one, photograph the colour, the coding key shape, any printed letter or number on the housing, and where its cable goes (screen, cluster or camera computer). Photograph each from straight on and from the side.
9. **Main ICC connector:** photograph the pin numbering on the housing and find **position 28** (on the assumption that Pulse's "cable #28" means pin 28, UNVERIFIED). Note the wire colour and gauge. Do not probe it.
10. **HSD cable and plugs at the screen end**, if reachable without removing the screen: count and colours.
11. **Any other plugs on the screen assembly** (motor/LIN, separate touch, power): count, colours and pin counts.

**Later, only with your OK and on a salvage part (not your car):**

12. Open a salvage ICC or screen and photograph the serializer/deserializer and touch-chip markings: DS90UB vs DS90UH, MAX9xxxx, or an LVDS-only TCON. That settles the link type and HDCP question.

Measurements (power-over-coax with a DC-blocked meter, sense voltage on cable #28, video signal) come in Phase 2, with proper pass-through adapters. They are not part of the first look.

---

## 11. Risks and blockers

| # | Risk | Effect | What we do |
|---|---|---|---|
| 1 | **Link is HDCP-encrypted (UH parts)** | Architecture A is not allowed. B passes the car's encrypted link untouched and we never decrypt it, which is very likely lawful (lawyer to confirm). Whether the screen shows our **unencrypted** video is UNVERIFIED | Build B only. If the screen needs HDCP from us, or an "encrypted only" setting would have to be switched off, treat it as risk 2 (stop). If our own content ever needs HDCP out, that needs an HDCP adopter licence and a UH part (cost UNVERIFIED) |
| 2 | **Screen won't show video without a proprietary check from the ICC** | Blocker. We never bypass a handshake or security access ([17 USC 1201](https://www.law.cornell.edu/uscode/text/17/1201), EU InfoSoc Art. 6) | Stop Option 3; fall back to Options 1, 2 and 4 |
| 3 | Screen start-up sequence can't be learned passively | B can't light the screen | A salvage pair gives us repeated, safe logging |
| 4 | **ICC slow to re-show the camera after hand-back** | Safety and FMVSS 111 / R158 problem | Park-only mode until proven; hardware-forced hand-back |
| 5 | Climate, defrost and rotation hidden while we own the screen | Usability and safety | Hard button, soft key always visible, auto return |
| 6 | GMSL NDA or minimum order refused | Delay or blocker for that link type | Prefer TI FPD-Link; ask ADI only if the car is GMSL (your call to contact) |
| 7 | Relay signal integrity and vibration at 3-6 Gbps | Black or flickering screen, even in bypass | Phase 2 relay-only test, a screened can, 360° shield bonding |
| 8 | Sleep and wake mistakes (Pulse saw the screen cycling on and off) | 12 V drain, or keeping buses awake; the SoC booting on every brief network wake or charging session; the ICC staying awake because its screen went missing | Switched feed preferred; INH-switched MCU; SoC only in "driver present / ON"; hand back before the car's sleep sequence; 3-night test plus charging and remote-command tests |
| 9 | CarPlay/AA licence for the bundled adapter unclear | Can't bundle | Sell the adapter separately; get a written agreement first; meet GPL duties for LIVI code |
| 10 | EMC near the radio, GNSS, LTE, key and TPMS receivers | Failing CISPR 25 / R10; Pulse's EU shipments waited on CE | Design to Class 5; pre-scan early; E-mark on the critical path |
| 11 | Liability (EU PLD 2024/2853 treats software as a product; US state law; NHTSA recall duties) | Cost and exposure | Hazard analysis and FMEA, plug-in reversible install, warnings, traceability, insurance |
| 12 | Heat and power (10-15 W in the console, plus about 1.3 W of relay coils), 12 V dips under heavy load | Resets, flash corruption | Read-only root filesystem, buck headroom, a thermal hand-back trigger |
| 13 | ICC fault codes or VIN problems if anything goes wrong | Dealer-tool repair (FAST) | No writes to the ICC ever; bypass by default |
| 14 | Install needs trim removal at the ICC | A bad HSD mating blacks out the screen | Keyed harness, clear guide, professional install recommended |
| 15 | **ICC only starts its screen at boot** | Black screen and no camera after hand-back. **Blocker for B** | First test in Phase 2; stop Option 3 if it fails |
| 16 | **Bypass path fails** (relay NC contact, extra connector pairs, PCB joints). The ARN relay has no published vibration rating or automotive qualification | Car's screen and camera black **even with the box off**; no software fallback | ISO 16750-3 vibration and thermal-cycle tests on the harness and relays; screened can; strain relief; restore to the stock cable in minutes, documented and kept in the car |
| 17 | Our CAN stub disturbs the Infotainment bus | Error frames on the bus that carries gear and camera signals to the ICC | Short stub or a CAN pod at DLC1; error-frame check in Phases 0 and 2 |
| 18 | CarPlay/AA audio has no path into the car | CarPlay without calls or navigation prompts | Bluetooth-phone or USB-audio option (Section 6); otherwise ship without CarPlay |
| 19 | UI toolkit licence and GPLv3 vs signed images | Per-unit royalties, or owners must be able to load their own SoC image | Safety in the MCU only; budget a commercial licence or go GPLv3 for the SoC image; lawyer |
| 20 | R10 says "immunity-related" | Full immunity testing; higher cost and time | Immunity pre-scan in Phase 4; budget €15k-40k (UNVERIFIED) |
| 21 | Centre-screen-only warnings hidden while we hold the screen | Driver misses an ADAS or system warning | Phase 0 list of such warnings; hand back on each, or whenever one could be active |
| 22 | EU road-legality of the modification (beyond E-mark). In Germany, for example, a change to a safety-relevant system can void the vehicle's operating permit | Owners may need an inspection or approval | Lawyer and a Technical Service to confirm per market (UNVERIFIED) |

---

## 12. How it talks to the 4-bus device

The 4-bus nRF9151 device (`design-v0.1.md`) listens on EV, Thermal, Body and Inverter CAN through DLC1, with TX unfitted by default.

Things that limit the options:
- The nRF9151 has **no BLE or Wi-Fi**. BLE phone pairing is out of scope in design-v0.1.
- Its 11-way J5 harness connector is fully used (power, ground, 4 CAN pairs).
- The box must **never** use the car's CAN to talk to it.

**Recommended: a private wired link, added in device v0.2.**
- A new small connector on the 4-bus device, JST GH 4-6 way, carrying:
  - **UART** (TX, RX), 3.3 V, isolated or buffered, to the box's supervisor MCU or SoC;
  - **AWAKE** (one line, device → box): high only while the device's pin-16 voltage says the car is awake. This is a second wake source for the box's MCU only; it never boots the SoC on its own, because pin 16 above 13 V may also mean the car is topping up its 12 V battery while parked (UNVERIFIED, design-v0.1 open item). The box never drives it back;
  - **GND**;
  - optionally **BOX_ON** (box → device), so the device knows the screen is ours.
- A short private cable runs between the two boxes. It is not a vehicle bus and is not on DLC1.
- **No back-powering and no ground loop.** The two boxes are fed from different points (OBD pin 16 vs our own fuse) and may sit at slightly different ground potentials. Use a digital isolator on UART and AWAKE (preferred), or at least series resistors with both ends set to input-disconnected while unpowered, as design-v0.1 Section 7.5 does for the CAN domain. A UART line idling high into an unpowered box would otherwise feed it through its ESD diodes and add to the device's sleep current.
- If the box is unplugged, the device carries on exactly as before.

**What flows on it:**
- **Device → box:** decoded live signals from the 4 buses (12 V state, HV battery state, thermal, charging, inverter data), the device's health and cellular status, and gear and speed as a **cross-check** only, if they appear on those four buses (UNVERIFIED). The box's own listen-only CAN stays the primary reverse source, so a fault in the device can never delay hand-back.
- **Box → device:** settings for display only, "screen in use", and requests to show cloud data.

**Remote-command rules:**
- Remote commands from the app go through the device only, under its existing rules (owner-only, one at a time, never automatic).
- They **cannot** wake the box, force a takeover, or change takeover state outside Park.
- The box never asks the device to transmit on any car bus.

**If no v0.2 device change is wanted:** the box gets its data on its own. It uses its listen-only CAN plus the Ocean Live cloud through the phone's hotspot, which needs a Wi-Fi radio in the box. (The CarPlay adapter's Wi-Fi is a private phone link and cannot be used.) There is no wired link, at the cost of less detailed live data.

**Sleep:** both sides stop talking when AWAKE drops. No polling, no reconnect loops.

---

## Open questions for you

1. Can you take the Section 10 photos (items 1-11) and open the FCC exhibits for 2ACRL-X297 in your browser?
2. Is adding the private UART connector to the 4-bus device in v0.2 OK?
3. Bundle the CarPlay/AA adapter (needs a Carlinkit agreement), or sell it separately?
4. Is Park-only enough for version 1, if hand-back timing doesn't allow driving mode?
5. Corrected costs put the box at about $190-360 in parts at 100 units, plus one-off costs. Is a price nearer Pulse's (about €544) acceptable, or should Option 3 wait until Options 1 and 2 show demand?
6. CarPlay audio: is adding a Bluetooth radio to the box (it pairs with the car like a phone) acceptable, or ship v1 without CarPlay?
7. UI licence: pay for a commercial UI licence, or make the SoC image GPLv3 so owners can rebuild it (safety stays in the locked MCU)?

---

## Review notes (16 Nov 2026)

A critical review of v0.1 against the sources and the hard rules. What changed:

**Wrong or unsupported part claims, fixed**
- Panasonic ARN10A4HX: was "rated to 6 GHz". Panasonic gives 8 GHz as a maximum, with VSWR and isolation specified only to 6 GHz (isolation 30 dB at 3-6 GHz). Added coil power (320 mW each), temperature range and life. Flagged that vibration, shock, DC carrying current and automotive qualification are not published (Section 2).
- FPD-Link IV: added that its higher line rates (to 13.5 Gbps) put the signal past the relay's specified range (Section 2 table).
- i.MX 8M Plus: "Toradex from $51.90" and "Olimex €64-70" were wrong for a usable 4 GB part. Store prices are $147-177 (Toradex, 1-99) and €150-156 (Olimex). Must be the Quad: Toradex lists the QuadLite without a VPU (Section 5).
- Supervisor MCU: removed RP2040 (no CAN controller; about 180 µA deep sleep). STM32G0B1 class instead (Section 4).
- Carlinkit adapter: "licensed" downgraded to UNVERIFIED (no Apple MFi record found; Google licensing unknown; USB protocol undocumented) (Section 6).
- UN R158 2.0 s: not found in the regulation text; marked UNVERIFIED. Added FMVSS 111's backing-event definition and S14.2 cold-start test (Section 3).
- "Cable #28" = pin 28: marked as our interpretation (Sections 1, 10).

**Fail-safe gaps, closed or flagged**
- "Hardware does this, not software" was overstated: the CAN Reverse path is MCU firmware. The reverse-lamp sense is now **required** as the firmware-free path, with a latent-fault agreement check at every R (Sections 3, short version).
- Watchdog: one-shot period set to ≤50 ms, kicked only by software-toggled GPIO; SoC heartbeat is now challenge-response with a frame counter (catches a hung UI with a live kernel).
- Coil driver: two series switches plus coil-current readback, so one shorted MOSFET can't hold the relay; pull-down defaults; a gate self-test before the first takeover of each wake, done with the coil off.
- Hardware button now drops the coil directly through a latch, not via the MCU.
- Added a failure-case table: power loss, ground loss, SoC crash, UI hang, MCU crash and update, shorted driver, bypass-path failure, Reverse during box boot, ICC boot, takeover, and ICC re-start, CAN loss, wrong decode, supply chatter.
- Added: no automatic re-takeover after a fault; minimum wait between takeovers; supply hysteresis; Park-only also checks wheel speed; prototype not driven on public roads until the bypass is proven.
- New blockers: the ICC may only start its screen at boot (now the first Phase 2 test and a stop gate); the bypass path is itself a new series failure point.
- Added: restore the screen's registers before hand-back; I2C bus recovery; disable our serializer while the relay is off (relay isolation 30-45 dB); dummy sink now doubtful and off by default.
- Added: centre-screen-only warnings, and defrost controls, as hand-back cases.

**Legal and encryption, made explicit**
- "Clear of HDCP whatever the link turns out to be" softened: B never touches the encrypted stream, but switching off an "encrypted only" setting in the screen counts as bypassing link encryption → stop unless a lawyer clears it.
- GPLv3 Installation Information vs signed images, and Slint's royalty-free licence excluding embedded systems: added, with the answer "safety only in the MCU" (Section 5). LIVI's GPL scope corrected (whole program, not "that part").
- R10: the box is very likely immunity-related, so full immunity testing; E-mark budget raised to €15k-40k (UNVERIFIED). EU road-legality of the modification added as a risk.

**Costs, corrected**
- Unit parts were about $300-450 (@10) and $190-300 (@100). Now about $320-650 and $190-360 with the cheap SoC, and more with the i.MX 8M Plus. Main changes: SoC price, custom HSD harness, carrier PCB, plus missing items (CAN lead or pod, hardware button, test and packaging).
- One-off costs now estimated (very roughly $35k-110k, or $350-1,100 per unit over 100 units). The +$100-250 target is met only at the cheapest corner at 100 units and only before one-off costs.
- Schedule: 15-24 months is more likely once CarPlay audio, licences and R10 immunity are included.

**Car-sleep risks, tightened**
- The SoC now boots only in the car's "driver present / ON" mode, not on any CAN traffic or the 4-bus AWAKE line (brief network wakes, 12 V top-up charging, charging sessions and remote commands no longer boot it).
- Always-on part redesigned around the transceiver's INH output, so the MCU is unpowered while asleep. A switched fuse slot is now preferred (zero sleep draw).
- Hand back **before** the car's sleep sequence; the undetectable "ICC link down" trigger removed.
- Corrected the combined sleep figure: with the 4-bus device's 20-55 µA average, ours together is about 70-105 µA, not ≤70 µA.
- Added the CAN stub risk on the Infotainment bus, a CAN pod option at DLC1, and the need for a DLC1 pass-through.
- Private UART/AWAKE link: isolation or input-disconnected pins to avoid back-powering and ground loops.

**Other fixes**
- Audio for CarPlay/AA was unsolved under "only through the car's normal Bluetooth or USB": now an explicit blocker with options (Section 6).
- The adapter's Wi-Fi can't give the box internet; the box needs its own Wi-Fi or the 4-bus link (Sections 5, 12). The adapter can't sit inside an aluminium enclosure.
- Phase 0 needs the Stage 1 dev kit (the 4-bus device isn't built and has no Infotainment channel). Phase 3 renamed (B is a switch, not an interposer). Immunity pre-scan and vibration tests added to Phase 4. SRS caution added to Section 10.

**Still UNVERIFIED and most important to settle:** whether the ICC re-starts its screen after hand-back; link type and UB/UH; whether the screen accepts our video with no ICC handshake; where gear, power mode and sleep live on CAN; whether a reverse-lamp feed can be reached without cutting; the relay's vibration life; Carlinkit's licensing; CarPlay audio route.
