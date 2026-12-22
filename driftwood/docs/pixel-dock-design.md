# Pixel Dock: board specification (draft 2)

Draft 2, 13 Dec 2026. It revises draft 1 after an electrical/USB-C review and a safety/product review. The
"Review changes" section at the end lists what changed, what was rejected and why. Owner's request: "add a
USB-C CAN add-on board, and then a video board as well" for the Pixel Nova Box.
This is a starting spec, not a released design.

How to read this: **[J]** means judgement with no direct source. Unmarked claims cite a source or a repo file.
**[verify]** means it must be checked on a bench or a car before parts are ordered. Prices are LCSC/JLC or TI
list prices seen in December 2026 and are not quotes.

---

## 1. Verdict and the idea

**Verdict: still worth pursuing, but it is a bigger job than draft 1 said.** [J] It needs the new dock module,
a small **video card revision** (a timing check that gates CARD_READY, plus a USB HID touch stack that the card
firmware does not have yet), and **supervisor and novalink firmware changes** (dock mode, a stronger heartbeat,
locked-down update commands). Do not lay out a PCB until the bench gates in section 9 (T1 to T4) pass.

**The idea.** One USB-C cable runs from the Pixel to a small **Pixel Dock module**. The cable carries three
things at once:

1. **Power** from the car to the phone. The dock is the power source and its PD controller owns VBUS.
2. **USB 2.0 data**, with the phone as USB host. Through a hub on the dock the phone reaches the supervisor
   (dashboard data only, section 6) and the video card's touchscreen.
3. **DisplayPort video** (DP alt mode), which a bridge chip turns into 4-lane MIPI DSI. That DSI feeds the
   existing video card exactly as the SMARC module's DSI does today.

So the Pixel drives the ICC centre screen directly, with no streaming. Touch comes back over FPD-Link to the
video card. The card presents it to the phone as a USB HID touchscreen (new card firmware, section 7).

**What the phone may and may not do (v1).** The in-dock Pixel is a **display and dashboard computer only**. It
reads decoded car data and sends a heartbeat. It has **no CAN transmit path of any kind** in v1, cannot pair
remote-command keys, and cannot reboot or update the supervisor or the card while the car is out of Park
(section 6). A stock Pixel with Play Store apps and monthly Google updates is treated as untrusted. That is a
change from the SMARC build, where the in-house signed Nova OS image was trusted with these privileges.

**Form factor (section 5):** the dock module is a **SMARC-size card in the Nova Core's SMARC slot**, in place of
the RK3568 module. The Nova Core PCB is unchanged; the video card needs a small rev (section 5). The owner asked
for two boards (a "USB-C CAN add-on" and a "video board"). They become two sections of one PCB, with the video
section as a fit option: [J] the DP lanes and USB data arrive on the same USB-C plug, and splitting them would
push four DP pairs through an extra board-to-board connector for no gain.

- **"CAN add-on" build (video section not fitted):** phone gets power and the supervisor data link (live car
  data on the phone's own screen). No CAN transmit, as above.
- **"CAN + video" build (all fitted):** the full Pixel Dock.

This changes one line of the Pixel Nova Box brief (not published) ("the ICC can't take a video input"):
true for the ICC itself, but with the video card the screen can show the phone's video, because the card takes
over the display link, not the ICC.

---

## 2. Which Pixel models qualify

The phone must output **DisplayPort over USB-C**. That rules out every Pixel before the 8.

| Model | DP alt mode | Since | Notes |
| --- | --- | --- | --- |
| Pixel 7 / 7a and older | **No** | - | Blocked by Google. Not usable. |
| Pixel 8 / 8 Pro | Yes | June 2024 Feature Drop (mirror) | https://www.androidauthority.com/google-pixel-8-displayport-support-june-feature-drop-3450476 |
| **Pixel 8a** | **Yes** | June 2024 update (mirror) | https://www.androidauthority.com/pixel-8a-display-output-3441590/ . Same USB controller as the 8. |
| Pixel 9 / 9 Pro / 9 Pro XL / 9 Pro Fold | Yes | Out of the box (Aug 2024) | Mirror only at launch. |
| Pixel 9a | Probably | Shipped with it | No Google statement found; vendor lists only. Its in-box cable is USB 2.0 and carries no DP. [verify] |
| Pixel 10 / 10 Pro / 10 Pro XL / 10a | Yes | Shipped with it | Listed for external output and desktop mode. |

**Extended display (not just mirror)** went generally available with **Android 16 QPR3** (March 2026 Pixel
Drop) on the Pixel 8 and newer (https://developer.android.com/blog/posts/android-devices-extend-seamlessly-to-connected-displays,
https://android-developers.googleblog.com/2025/06/developer-preview-enhanced-android-desktop-experiences-connected-displays.html).
The 2025 preview named the Pixel 8 and 9 series; the 8a was not named separately. [verify on the 8a]

**Recommendation: the Pixel 8a, on Android 16 QPR3 or later.** It has DP out, it is the cheapest model with
7-year support (to May 2031), and it is already the pick in the Pixel Nova Box brief.
The **Pixel 8** is the fallback if the 8a fails test T1. [J]

Resolution: Google publishes no limit; vendors report 1080p60 and 1440p60 working. Our panel needs about
1080 x 1920 at 60 Hz, about 148.5 MHz pixel clock (exact timing read on the first car, T7), which is 3.56 Gbit/s
of pixel data: 2-lane HBR or 4-lane RBR covers it. The phone will still train at the highest rate the sink
advertises, so the bridge must cap its DPCD link rate (section 3) and the board is laid out for HBR2 anyway.
[J, from the Pixel kernel DP driver `exynos_drm_dp.c`, which filters modes only by link bandwidth]

---

## 3. Block diagram and signal paths

```
                       USB-C cable (USB 3.2 Gen1 rated, DP-capable, <= 1 m, no extensions)
  +---------------+    VBUS | CC1/CC2 | SSTX/SSRX x4 (DP ML0-3) | SBU1/SBU2 (DP AUX) | D+/D- (USB 2.0)
  |  Pixel 8a     |=========+=========+==========================+====================+===================+
  |  USB host,    |                                                                                       |
  |  DP source,   |   +----------------- PIXEL DOCK MODULE (SMARC-size, 82 x 50 mm, 6 layers) ----------+ |
  |  power sink   |   |  J1 USB-C receptacle (24-pin, full-featured) at the module edge + ESD on all pins | |
  +---------------+   |    |CC (via CC isolation sw.)  |SS x4      |SBU1/2        |D+/D-     |VBUS      |<+
                      |    v                           v           v              v          ^           |
                      |  +--------------------+   +---------------------+   +-----------+   |           |
                      |  | U2 TPS25763-Q1     |-->| U6 TUSB1064-Q1      |   | U3 CH334P |   |           |
                      |  | PD controller, DRP |I2C| DP sink-side mux:   |   | USB2 hub  |   |           |
                      |  | DP alt mode SINK   |   | ML0-3 + AUX x-point |   +--+--+--+--+   |           |
                      |  | 12 V -> VBUS       |   | (orientation)       |      |  |  (3,4 not fitted)    |
                      |  | buck-boost, owns   |   +----+-----------+----+      |  |                      |
                      |  | VBUS + discharge   |-------------------------------------------------- VBUS --+
                      |  | GPIO0 = HPD RX  <---------+   |ML x4    |AUX(AC-coupled, biased)            |
                      |  +---^---------^------+      |   v         v                                   |
                      |      |VIN      |PORT_EN      | +----------------------------+                    |
                      |      |         |             +-| U1 LT7911D (DP RX only)    |                    |
                      |  12 V input:   |    RX_HPD out | CC pins unused [verify]     |                    |
                      |  fuse, TVS,    |               | DPCD cap: HBR, 4 lanes      |                    |
                      |  ideal diode + |               | DSI port A x4, NON-BURST    |                    |
                      |  OV cut-off    |               | w/ sync pulses, cont. clock |--- GPIO: VIDEO_VALID
                      |      |         |               +-------------+--------------+    (MSA = panel mode)
                      |      |   AND: PHONE_PWR_EN & V5_GOOD          |DSI x4               |              |
                      |      |         |               U5 CH343P <-- hub port 1             |              |
                      +------|---------|---------------------|-------|----------------------|--------------+
                             |         |                     |       |                      |
  SMARC MXM edge fingers     |    S149 SMARC_SLEEP_N    P129/P130    S125-S138 LCD0      S127 LCD0_BKLT_EN
  (Nova Core slot, PCB       |    (sup PA12, dock      SER0 (1.8 V)   DSI                 -> J11 pin 71
   unchanged)                |     pull-down = off)        |          |   USB P69/P70      |
                       Y-lead from                    U501 A1/A2 ->  J11 3-29  (USB_VID)    |
                       Nova Core J1                   sup USART1           |    J11 33/35   |
                       power harness                  PB6/PB7              |       |        |
                       (SW12)                         (novalink:           v       v        v
                                                      data + heartbeat  VIDEO CARD (rev B): DS90UB941AS DSI0,
                                                      only, no TX)      card STM32: USB HID touch (new fw),
                                                           |            CARD_READY = link & PCLK & timing
                                                           |            window & VIDEO_VALID (new)
                                                           v                       |
                                                Supervisor: allow-list, gate,      v
                                                reverse rule, warnings -> stock   relays (NC = stock ICC)
                                                (CAN TX never from the dock link)  -> HSD -> ICC centre display
```
SMARC SER2 (P136/P137), which reaches the **nRF9151's** SMARC UART through U501 A3/A4 (hw/tools/design.py), is
**not connected** on the dock. SMARC_PWRBTN_N (P128) is **not connected** on the dock. Card 2 (J13, DSI1) is not
fitted in a Pixel build.

### Signal paths

**Power.**
- Car 12 V (switched, SW12) reaches the dock through its own 2-pin lead (J2), a Y-split from the Nova Core J1
  power harness. [J] It must not come from the Nova Core's V5: that rail is already at its 5 A rating in the
  worst case (hw/README.md "5 V budget").
- The 12 V goes **straight into the PD controller**. The TPS25763-Q1 has an integrated buck-boost (VIN 5.5 to
  18 V, 40 V maximum), is AEC-Q100 grade 1 (-40 to 125 C), and delivers up to 65 W on VBUS
  (https://www.ti.com/product/TPS25763-Q1). So **the PD controller owns VBUS**: it drives it only after a valid
  attach or role swap, and handles discharge on detach. The draft 1 TPS54560B buck and the separate,
  supervisor-driven VBUS load switch are deleted. That removes the "buck on, PD controller off" state and the
  backfeed path the review found. VBUS discharge and reverse-current behaviour to be confirmed in the datasheet
  (SLVSGO0) [verify].
- **12 V input protection.** The Nova Core's SMCJ28CA clamps above the TPS25763-Q1's 40 V absolute maximum at
  high surge current, so the dock adds an ideal-diode controller with an over-voltage cut-off (around 20 V) and
  back-to-back FETs in front of the TVS, fuse first. [J; candidate LM74502-Q1, part to be confirmed]
- v1 offers **5 V / 3 A only** (15 W), so the PD side stays simple. Whether the 8a runs and bypass-charges at
  5 V / 3 A while driving the display is unmeasured. [verify, T2; 9 V is a firmware option on the same part]
- The dock's logic (LT7911D, TUSB1064-Q1, hub, CH343P, about 0.5 W [J]) runs from the SMARC VDD_IN pins (Nova Core
  V5). Removing the RK3568 module frees far more than that.
- **Phone power enable.** The PD port is enabled only when **PHONE_PWR_EN AND V5_GOOD** are both true, in
  hardware: one AND gate drives the TPS25763-Q1 port-enable input and the CC isolation switch. PHONE_PWR_EN is a
  **dedicated** supervisor line, SMARC_SLEEP_N (S149, supervisor PA12; no firmware or bootloader uses it today),
  with a pull-down on the dock, so a supervisor reset or bootloader run means "phone power off". [verify the
  pin is free on the LQFP-48 and has no pull on the Nova Core]
- **CC isolation.** A normally-open low-capacitance switch in CC1/CC2 is closed only while the port is enabled.
  When the dock is unpowered (car off) or phone power is off, the phone sees **nothing attached**. Without it,
  an unpowered PD controller presents dead-battery Rd, the phone (a DRP) becomes source and powers the dock from
  its own battery all night, and may re-enter DP mode. [J; part to choose]

**USB data (phone = host).** USB 2.0 runs on D+/D-, separate from the DP lanes in every DP pin assignment (TI
SLVA844, https://ti.com/lit/SLVA844). With 4 DP lanes (pin assignment C) only USB 2.0 is left; 480 Mbit/s is plenty.
The hub U3 (WCH CH334P, already used on the Nova Core as U1205) has:
1. CH343P USB-to-UART, to **SMARC SER0 (P129 TX, P130 RX), 1.8 V I/O**, through U501 A1/A2 to supervisor
   USART1 PB6/PB7 (hw/tools/design.py). This is the **only** path from the phone to any MCU on the Nova Core.
2. SMARC USB pins P69/P70 (USB_VID) to J11 33/35, to the video card's USB HID touchscreen.
3. **Not fitted.** Draft 1 wired it to SMARC USB0 / the Nova Core hub U1205, which would give the phone the
   CarPlay dongle, card 2's USB and the expansion fingers. Pads only, DNP by default.
4. **Not fitted.**

**Video.** Phone DP (alt mode, pin assignment C, 4 lanes) -> J1 SS pairs -> TUSB1064-Q1 (sink-side mux; flips
main link and AUX for plug orientation) -> LT7911D DP RX -> MIPI DSI port A, 4 data lanes + clock -> SMARC LCD0
pins S125-S138 -> Nova Core J11 pins 3-29 -> video card DS90UB941AS DSI0 -> FPD-Link III -> relays -> centre
display.

- **AUX/sideband.** SBU1/SBU2 -> ESD -> TUSB1064-Q1 AUX crosspoint -> 100 nF AC-coupling and the AUX bias
  network -> LT7911D AUXP/AUXN. **Copy TI's TUSB1064 UFP_D (sink) reference schematic exactly**, including the
  pin-assignment-E AUX polarity note (TI SLYY228, https://ti.com/lit/eb/slyy228/slyy228.pdf;
  https://www.ti.com/document-viewer/lit/html/SLLSFP0/GUID-17D42272-E460-4958-ADF4-C60C0F463F99).
- **HPD.** The LT7911D RX_HPD output goes to the TPS25763-Q1 **GPIO0 configured as HPD RX**. The controller
  sends HPD to the phone in-band as DP Status/Attention messages. TI: "The TPS25763-Q1 supports the DisplayPort
  alternate mode as a DP sink ... the corresponding HPD pin operates as an input (GPIO0 set to HPD RX)"
  (SLVSGO0 section 8.3.10, https://ti.com/document-viewer/lit/html/SLVSGO0/GUID-155441E8-98E3-459E-AC5D-DB7FE7BD1087).
- **Mux control.** The TPS25763-Q1 sets the TUSB1064-Q1 mode and orientation over I2C or GPIO after DP entry.
  [verify that its firmware drives a TUSB1064 directly; fallback: a small MCU on the dock reads the controller
  status and writes the mux]
- **Link rate.** The LT7911-family DP receiver goes to 5.4 Gbit/s (HBR2). Cap MAX_LINK_RATE in the bridge's DPCD
  to HBR (2.7 Gbit/s) if its firmware allows [verify with Lontium], and route the SS pairs for HBR2 regardless.
- **DSI mode.** The card firmware leaves the 941AS in **DSI reference clock mode** with continuous clock, 4 lanes
  (`fw/app/card/src/serdes.c`, BRIDGE_CTL = 0x8C). In that mode the FPD-Link pixel clock is derived from the DSI
  clock: fPCLK = fDSI x lanes / 12 (TI SNLS640C section 8.4.2.2.1, https://www.ti.com/lit/ds/symlink/ds90ub941as-q1.pdf).
  So the DSI lane rate must be exactly **24 x PCLK / 4 = 6 x PCLK**: 891 Mbit/s per lane and a 445.5 MHz DSI clock
  at 148.5 MHz. Therefore the bridge runs **non-burst with sync pulses, continuous clock**. Burst mode (draft 1)
  runs the DSI clock faster and gives a wrong pixel clock. The LT7911 datasheet lists only "Burst Mode and Command
  Mode" [J: Lontium firmware usually has a non-burst setting]; non-burst is a **T3 question to Lontium**. The
  supervisor writes the real DSI clock to card register REG_DSI_CLK_MHZ (default 446 in `fw/app/card/src/main.c`),
  which sets TSKIP. The other option, 941AS external REFCLK mode, needs a clock frequency-locked to the phone,
  which the card does not have [J].
- Both chips have lane-rate margin at 0.89 Gbit/s: LT7911D up to 1.5 Gbit/s per lane, 941AS 150 Mbit/s to
  1.5 Gbit/s (SNLS640C).

**Video valid.** The LT7911D reads the incoming stream's MSA (timing). The dock drives **VIDEO_VALID** high only
when the MSA matches the panel mode (an LT7911D GPIO under its firmware [verify]). It goes out on SMARC
LCD0_BKLT_EN (S127), which already reaches the card on **J11 pin 71** (hw/tools/design.py). The card does not
route that pin today, so **card rev B** connects it to a card MCU input (section 5).

**Touch.** Display touch controller -> FPD-Link back channel -> 941AS I2C pass-through -> card STM32 -> USB HID
digitizer on USB_VID -> hub port 2 -> phone. **This is new work, not reuse:** the card hardware is wired (STM32
PA11/PA12 to USB_VID, hw/tools/card_design.py), but the card firmware has no USB or HID code (`fw/app/card/src`),
and the touch IC inside the ICC display is still unidentified (docs/nova-design.md 4.4; tap.c is a discovery
tool). On Android, a USB touchscreen with no port association follows the default viewport rules, and port
association needs `/vendor/etc/input-port-associations.xml`, which a stock phone cannot change
(https://source.android.com/docs/core/display/multi_display/input-routing). So "external touch lands on the
external display" is **[verify in T5]**, and the fallback stays: a vendor USB interface with raw points that the
app dispatches into its own views.

**CAN.** Car CAN -> transceivers -> MCP2518FD -> supervisor. The supervisor sends decoded signals (speed, gear,
climate state) to the phone. **The dock link carries no transmit request in v1** (section 6).

---

## 4. Chosen parts

| Function | Part | LCSC / source | Price seen | Why / notes |
| --- | --- | --- | --- | --- |
| PD controller, owns VBUS | **TI TPS25763-Q1** (VQFN-HR 29-pin, 6 x 5 mm, wettable flank) | https://www.ti.com/product/TPS25763-Q1 ; datasheet SLVSGO0 | TI page shows no price; [J] $3-5 | AEC-Q100 grade 1 (-40 to 125 C), ACTIVE. DRP/DRD, **DP alt mode as a DP sink** with HPD RX on GPIO0, integrated buck-boost from 5.5-18 V VIN (40 V max), up to 65 W. Fits a car and deletes the buck and load switch. [verify: DR_Swap / PR_Swap support and UFP data role while source, in TI's configuration tool; VBUS discharge; dead-battery behaviour; LCSC stock] |
| DP sink-side mux | **TI TUSB1064-Q1** | https://www.ti.com/document-viewer/lit/html/SLLSFP0/GUID-17D42272-E460-4958-ADF4-C60C0F463F99 | [J] $2-3 | Automotive UFP_D crosspoint for main link and AUX, pin assignments C/D/E. Copy TI's sink reference exactly. |
| DP -> MIPI DSI | **Lontium LT7911D** (QFN-64 7.5x7.5, -40 to 85 C), used as a **DP receiver only** | C5310990 (JLC page, no price, likely no stock) | not found; [J] $6-12 | 1/2/4-lane DP to 4-lane DSI up to 1.5 Gbit/s, EDID in flash. Its own CC/PD is **not used**. Public LT7911D schematic: https://e2e.ti.com/cfs-file/__key/communityserver-discussions-components-files/6/SCHEMATIC-_5F00_-P04_5F00_LT7911D.pdf (wires UCC1/UCC2, RX_HPD, AUX only). Datasheet and firmware need a Lontium agent / NDA. Not AEC-Q100. [verify with Lontium, T3: runs with an external PD controller and CC unused; non-burst DSI; DPCD rate cap; MSA-valid GPIO] |
| Supervisor link | **WCH CH343P** USB-UART (TQFN-16) | C2846043 | [J] ~$0.6 | CDC-ACM (works with usb-serial-for-android), VIO 1.8-5 V, so it talks to SMARC SER0 at 1.8 V directly (https://www.lcsc.com/product-detail/C2846043.html). |
| USB 2.0 hub | **WCH CH334P** | C5373042 | $0.40 | Already in the Nova Core BOM (U1205). Ports 3-4 DNP. |
| 12 V input | fuse + ideal diode with OV cut-off (candidate LM74502-Q1) + back-to-back FETs + TVS | - | [J] $2-3 | Keeps VIN under the TPS25763-Q1's 40 V maximum during load dump. |
| CC isolation | normally-open low-capacitance 2-channel analog switch | not chosen | [J] $0.3 | Open unless PHONE_PWR_EN AND V5_GOOD. |
| ESD | TPD4E05U06 (SS lanes), USBLC6-2SC6 (D+/D-), a low-cap TVS on SBU and CC | USBLC6: C7519 | - | SBU ESD was missing in draft 1. |
| USB-C receptacle | 24-pin full-featured, mid-mount, at the module edge | not chosen | - | All 4 SS pairs plus SBU. |
| Touch path | card STM32 (existing), **new firmware** | - | - | Section 7. |
| Supervisor, CAN, gate | Nova Core U201, U301-U311 | - | - | Hardware unchanged; firmware changes in section 7. |

**Rejected or demoted PD parts.**
- **TPS65987D** (draft 1 fallback): TI marks it "not recommended for new designs" and rates it -10 to 75 C ambient
  (https://www.ti.com/product/TPS65987D). Not fit for a car.
- **TPS65994AD** (suggested by the electrical review): TI's page lists it as **not recommended for new designs**
  and names DisplayPort **source** support only, with no UFP_D (https://www.ti.com/product/TPS65994AD). Rejected.
- **TPS26743E-Q1**: automotive, DRP, DP alt mode listed, but TI's page does not say DP sink, and it has no
  integrated buck-boost (https://www.ti.com/product/TPS26743E-Q1). Second choice if the TPS25763-Q1 role flow
  fails. [verify]
- TPS25750/25751 (no DP alt mode), STUSB45xx/47xx (no alt mode), RT1716 (TCPC only): as in draft 1.
- **LT7911D doing its own PD ("architecture A" in draft 1): dropped.** The datasheet draft 1 cited
  (https://dfsimg1.hqewimg.com/group1/M00/20/3C/wKhk7mHX6yyAD-_jAAqQDGajRlw324.pdf) is for the **LT7911**
  (QFN-128), not the LT7911D. It lists adapter-side CC/VBUS pins and "Power from phone or adapter mode selection"
  with PD 2.0 only, and even there the adapter port expects a real Type-C/PD charger, not a bare 5 V buck. The
  public LT7911D schematic wires no adapter CC and no VBUS switch. Nothing public shows the LT7911D sourcing
  power to a phone.
- **LT7911UXC** (BGA-169, full PD 3.0): kept only as a note. It would replace three chips but needs BGA routing and
  Lontium firmware; C5310989, $13.03 at 100, stock 0.

**Alternatives that avoid DSI (later card rev, not v1) [J]:** TI DS90UB983-Q1 (DP to FPD-Link, AEC-Q100, LCSC
C20416413, $14.66 at 100, stock 0; needs a new video card and its own Type-C front end, https://ti.com/product/DS90UB983-Q1);
LT8711HE DP->HDMI + DS90UB949A-Q1 (two chips where one does); Toshiba TC358860XBG (DP->DSI, register-configured;
DSI tops out at 1.0 Gbit/s per lane, little margin at 0.89, and it would still need non-burst support).

### USB-C role flow

Required roles: phone = power sink + USB host (DFP) + DP source; dock = power source + USB device (UFP) + DP sink
(UFP_D). Only the data host may enter DP mode (TI SLVA844 section 2). Two flows are possible with a DRP controller;
T2 picks one:

- **Flow 1, source first (preferred) [J]:** the dock attaches as source (Rp) and powers VBUS; by default it is
  then DFP, so it offers or accepts **DR_Swap** to become UFP. The phone becomes host and enters DP mode. The dock
  never sinks from the phone, and nothing fights over VBUS. Risk: the Pixel must accept or request DR_Swap.
- **Flow 2, sink first then PR_Swap:** the dock attaches as sink, the phone (source + host) enters DP mode, then
  **PR_Swap** makes the dock the source without changing data roles. TI documents this dock flow
  (https://ti.com/document-viewer/lit/html/SLVAE11A/GUID-6D0D820F-20D6-4F2F-83A5-F0EBEACC0063). The controller
  drives VBUS only at the PR_Swap point the spec allows.

In both flows: **block PR_Swap and refuse to sink while PHONE_PWR_EN is low**, and open CC (section 3) when phone
power is meant to be off. A phone with a flat battery may come up as data device; that needs DR_Swap or a short
CC disconnect and re-attach once it has charged. [verify on the Pixel, T2]

---

## 5. Form factor

| Option | What changes | Verdict |
| --- | --- | --- |
| **(1) SMARC-size dock module in the Nova Core's SMARC slot** | New small board, video card rev B, supervisor/card/novalink firmware. Nova Core PCB, CAN gate hardware and harness unchanged (plus a 12 V Y-lead). | **Chosen for v1** [J] |
| (2) Dock board plugging straight into the video card's J1 (DF40 80-pin) | Needs its own supervisor, CAN controllers, TX gate, 12 V chain and nRF9151 | Rejected: rebuilds the Nova Core and re-opens every safety review. [J] |
| (3) New Nova Core variant with USB-C, PD and bridge on board | New 6-layer core PCB | Later, only if volume justifies it. [J] |

Reasons for (1):
- **The relay AND gate, reverse-gear rule, CAN TX gate and heartbeat timeout stay in hardware and firmware the
  phone cannot change** (hw/README.md; docs/nova-design.md 4.2, 4.3, 6.4).
- **The SMARC pins carry what the dock needs:** LCD0 DSI to J11, USB_VID to card 1 touch, SER0 to the supervisor,
  SLEEP_N as a dedicated phone-power enable, LCD0_BKLT_EN to J11 pin 71 for VIDEO_VALID.
- **One Nova Core for both products.** [J]

**Video card rev B (small).** Route J1 pin 71 (LCD0_BKLT_EN = VIDEO_VALID) to a free card MCU input with a
pull-down, so CARD_READY can require it. Firmware changes in section 7. A card without rev B must never be used
with the dock. [J]

**Mechanics.**
- **No receptacle-to-plug USB-C extensions:** the Type-C spec does not allow them. The receptacle sits at the
  module edge and must reach the enclosure wall, or sits on a small panel board joined by a short board-to-board
  flex rated for the DP lanes. [verify enclosure fit]
- **Plug retention.** Phone USB-C plugs work loose with vibration, and a cable pull must not lever a gold-finger
  card out of its socket. Use a panel-mounted receptacle (not a cable hanging off the SMARC card), a cradle that
  captures the phone's plug, and strain relief on the cable. [J]
- A gold-finger SMARC card needs a 1.2 mm board with hard gold and a bevelled edge [J]. Board 82 x 50 mm (SMARC
  short), 6 layers [J]: four DP pairs laid out for HBR2 plus 5 DSI pairs.

---

## 6. Safety design

The safety requirements are unchanged. Draft 1 claimed the design met them "without trusting the phone". Against
the firmware as written that was false: the phone would have inherited every privilege of the in-house SMARC
image. Draft 2 removes those privileges in hardware where it can and in firmware where it must.

### 6.1 CAN transmit (comfort only, never ADAS, brakes or steering)

- **No TX path from the dock in v1.** In the firmware, NL_TX_REQ is "nRF9151 -> sup" only
  (fw/lib/novalink/include/novalink.h:33), handled only on the nRF link (fw/app/supervisor/src/nrf_link.c). The
  compute-module link handler has no TX case (fw/app/supervisor/src/link.c). The gate needs TX_EN_SUP **and**
  TX_EN_NRF, and the nRF raises its half only for an Ed25519-signed, counter-checked command from a paired phone
  (docs/nova-design.md "Command security"). Adding a phone-to-supervisor TX path would mean either the supervisor
  drives both halves or the nRF accepts unsigned requests. Both remove the "two independent chips must agree"
  property, so **draft 1's "phone sends requests over the UART" path is withdrawn.**
- **If in-car comfort commands are wanted later**, the in-car Pixel signs with its own paired key through the
  normal nRF path, like any phone, with the same rate limit and history. It is never a supervisor-only path.
- **Allow-list classes.** The only candidate entry today is the ICC lock-request message (central lock; hw/README.md
  "Nova Key"), which is a security function, not comfort. Split the allow-list into classes: an in-car key may
  reach climate / seat-heat entries only (none captured yet); lock/unlock stays on the signed nRF path plus UWB
  presence (Nova Key), never the in-car Pixel's key. [firmware change]
- The hardware gate is unchanged: U309 AND, U310 one-shot (2 s max), CAN1 of a SuperNova only; Flare and Quasar
  builds are listen-only in hardware.
- **No raw-frame TX message exists in novalink.** Pin that with a supervisor unit test that rejects every
  unknown or TX-like message type on the compute link. NL_CAN_FILTER and NL_TAP_CTL stay reachable; they are
  receive-side only.

### 6.2 Pairing and remote-command enable

- novalink.h:37 defines NL_NRF_PAIR as "SMARC -> nRF: a phone's public key to pair". It travels on the nRF's own
  SMARC UART (fw/nrf/src/main.c `from_smarc`), which is SMARC **SER2**. The nRF also accepts NB_BOOT_ENTER there.
- **The dock does not connect SER2.** The phone therefore cannot pair a key, unpair keys, or reboot the nRF.
- Draft 1 would have let the Pixel draw the "confirm on the car's screen" prompt and receive the touch that
  approves it, so a malicious app could pair an attacker's key and approve itself: remote unlock. In dock builds,
  **pairing needs a confirmation the phone cannot fake.** v1: pairing at install time through a service cable on
  SER2 test pads (physical access is the confirmation). Later [J]: a physical input the supervisor sees on CAN (a
  steering-wheel or lock-button sequence in Park), or the card MCU drawing its own prompt with the relays dropped.
- Audit every place that relays NL_NRF_PAIR or an enable command so none can be reached from SER0.

### 6.3 Updates and reboots from the phone

- link.c accepts 0x50 NB_BOOT_ENTER and NL_CARD_BL from the compute link at any time. A phone app could cycle the
  supervisor at will (denial of service on CAN monitoring and power management). Each supervisor reset drops the
  5 V rail (docs/updates.md "Power during an update"), so the dock and the screen drop too.
- **Dock mode: accept NB_BOOT_ENTER and NL_CARD_BL only in Park at speed 0**, rate-limited. [firmware change]
- **Anti-rollback:** add a monotonic minimum-version check in the bootloader so a phone cannot push an older signed
  image with a known bug. docs/updates.md describes signed images but no rollback rule. [firmware change]
- The bootloader "presses the module's power button" (fw/boot/src/board_core.c, PA15 / SMARC_PWRBTN_N). That is
  why PHONE_PWR_EN moved to the dedicated SMARC_SLEEP_N line and PWRBTN_N is left unconnected on the dock.
- **USB reach.** The CH343P on SER0 is the only path from the phone to the supervisor. Hub ports 3-4 are DNP, so
  the phone does not reach the Nova Core hub (CarPlay dongle, card 2, expansion). The card's USB exposes **HID
  only** (plus the optional raw-touch vendor interface): no USB DFU or vendor update interface in card firmware,
  and the card's BOOT0 / option bytes must block the STM32 ROM USB DFU. [verify on card rev B]

### 6.4 Driver display, telltales and ICC warnings

- Only the centre screen is taken over. Card 2 (J13, DSI1) is not fitted in a Pixel build. The cluster is never
  touched.
- **ICC warnings:** the dock build inherits docs/nova-design.md's rule "ICC shows a warning that needs the screen
  -> mux to ICC, < 200 ms". The supervisor decodes it from CAN and drops VID_SEL whatever the phone does.
  [verify which warnings are on CAN, as for the SMARC build]
- **Content while driving.** The hardware cannot see what the phone draws. When the gear leaves Park the supervisor
  tells the app to pause video apps (docs/nova-design.md 4.3), and the device-owner kiosk installs no video players
  and limits lock-task mode to an allow-list (Nova, navigation, music). Driver-distraction compliance therefore
  depends on the phone's kiosk policy. That is weaker than the SMARC build, where the OS is ours. [J] It is stated
  as a known limit, not hidden.

### 6.5 Stock ICC comes back on any failure (relays default released)

**What proves the screen is good.**
1. **Card (new):** CARD_READY = init_ok AND ser_pclk AND **timing in the panel window** AND **VIDEO_VALID** from the
   dock, and ser_link within 0.5 s of the relays closing (before that the display isn't on the card). Today it is
   the same without the timing and VIDEO_VALID (fw/lib/takeover), so a
   640x480 fail-safe mode (25 MHz, below the 941AS's 50-210 MHz dual-link range) or a landscape mode would engage
   the relays and show garbage. With the gate, a wrong mode never reaches the screen.
2. **Phone heartbeat (extended):** struct nl_heartbeat is {uptime_ms, wants_nova, app_state} today
   (novalink.h:70-74). Any app or background service holding the CDC port could keep VID_SEL high over a frozen
   frame, a notification shade, an update dialog or a mirrored phone screen. Draft 2 adds a **Choreographer frame
   counter** and the **Display ID** of the display the Nova activity is actually on. The supervisor requires the
   counter to increase and the display ID to be the DP display. This is still the phone's word. A stronger,
   phone-independent check (the card verifying a rolling pixel marker on the wire) needs pixel access the card
   does not have; it is an open question, not v1.
3. **Supervisor hysteresis (new):** after any drop, stay on stock for at least 5 s, with back-off on repeats, and
   count relay cycles. That stops a loose plug from making the relays chatter. [J]

| Event | What happens | Time |
| --- | --- | --- |
| Phone unplugged | CC detach; HPD drops; VIDEO_VALID drops; card drops CARD_READY on its next loop; relays release. USB drops too, so the heartbeat stops. **[verify on the T1/T4 rig]**: if the LT7911D keeps clocking DSI or sends black after DP loss, the 941AS keeps its FPD-Link lock (in DSI reference mode the serializer follows the DSI clock), and only VIDEO_VALID / the timing check catch it. | Card loop is 20 ms (`k_msleep(20)`), so up to about 20 ms + relay time; 500 ms heartbeat backstop |
| Wrong video mode (640x480, landscape) | Timing window fails or VIDEO_VALID low; CARD_READY never rises; relays stay on stock. | Never engaged |
| Phone app crash or freeze | Frame counter stops; supervisor drops VID_SEL after 500 ms. | 500 ms |
| Background service alive, UI dead or on the wrong display | Counter stalls or display ID wrong; VID_SEL drops. | 500 ms |
| Phone reboot, thermal shutdown, OTA restart | DP drops (as unplug) or heartbeat stops. | 20 ms to 500 ms |
| Phone screen off or lock screen | External output stops or the activity leaves the DP display; counter / display check fails. | 500 ms |
| Dock power lost or bridge fault | No DSI, no VIDEO_VALID, card drops ready; relays release (NC contacts). | up to about 20 ms + relay |
| Supervisor reset or bootloader | 5 V drops (dock and card unpowered, relays release); PHONE_PWR_EN pulled low, so CC opens. | immediate |
| Reverse gear | Supervisor drops VID_SEL whatever the phone does (docs/nova-design.md 4.3). | < 100 ms |
| ICC warning needing the screen | Supervisor drops VID_SEL. | < 200 ms |
| Gear leaves Park | App told to pause video apps; kiosk policy (6.4). | - |

**Android updates.** Device-owner SystemUpdatePolicy can postpone an OTA once for 30 days, but monthly security
patches are not affected; freeze periods last at most 90 days with 60 days between them, and Google Play system
updates download on their own (https://developer.android.com/reference/android/app/admin/SystemUpdatePolicy). So the
fleet will run Google's monthly builds within weeks; the March 2026 QPR3 drop was itself widely reported as buggy
(https://heise.de/-11260286). Design consequence: **a new phone build must be a safety non-event**, which the
card-side gate above provides (anything wrong falls back to stock). Also [J]: keep a canary phone on beta builds;
the app reports its build fingerprint, and the supervisor or server can hold takeover off on builds not yet
validated.

**Overheat.** The phone's thermal limits shut it down (55 C skin / 60 C battery on the 8 Pro), which falls back as above. The app reports battery temperature;
the supervisor drops PHONE_PWR_EN above a limit set from T6. This is the phone's word too, so the PD controller's
own thermal protection and the phone's shutdown are the real limits. Mount the phone out of the sun. [J]

**Power when parked.** The dock's 12 V comes from SW12, so phone power stops when the car is off [verify that SW12
is the KL15-switched feed]. CC isolation then makes the phone see nothing attached, so it does not power the dock
from its own battery. The supervisor can drop PHONE_PWR_EN earlier while the car is awake but parked. Measure the
phone's drain in both states in T2.

**Daily cold start.** [J] Each morning the phone may be asleep, low, or mid-update. The supervisor keeps the stock
ICC until the full chain (attach, DP, VIDEO_VALID, timing, heartbeat with a rising counter) is up, with no
timeout pressure. Measure time-to-Nova on a cold phone, and the flat-battery DR_Swap path, in T2 and T8.

---

## 7. Software pieces

**Nova on the Pixel (Android app, device owner).**
- **Placement on the external display:** watch DisplayManager for the DP display, then start the dashboard
  activity there with ActivityOptions.setLaunchDisplayId, or show a Presentation. In QPR3 desktop mode ask for
  full screen or use a Presentation. Handle display removed.
- **Heartbeat:** sent from the UI thread with a Choreographer frame counter and the Display ID the activity is on
  (novalink change, section 6.5). Also report build fingerprint and battery temperature.
- **Phone screen:** a black full-screen activity on the OLED. The phone must stay awake: turning its screen off
  ends external output.
- **Kiosk:** device-owner provisioning, lock task mode with an app allow-list, setKeyguardDisabled, no video
  players installed. setShowWhenLocked(true) on the dashboard activity.
- **Resolution:** the dock EDID advertises only the panel mode. Trap: Pixel's composer looks for 1920x1080 or the
  largest mode no taller than 1080, so a portrait-only EDID may start at 640x480 [J, from hardware/google/graphics
  ExynosExternalDisplay]. Set 1080x1920 once in Settings > External displays; keep the EDID vendor, product and
  serial stable. A wrong mode is now harmless (card gate) but leaves the stock ICC on.
- **Supervisor link:** Android USB host API plus usb-serial-for-android (CDC ACM). Receive data, send heartbeat.
  No TX, no pairing, no updates while moving.

**Supervisor firmware (STM32G0B1).**
- Dock mode: no SMARC power sequencing; PHONE_PWR_EN on PA12 (SMARC_SLEEP_N), default low; bridge reset on
  SMARC_RST_N; extended heartbeat check (counter rising, display ID); 5 s hysteresis and relay-cycle count;
  NB_BOOT_ENTER and NL_CARD_BL only in Park at speed 0; unknown-type rejection test; writes REG_DSI_CLK_MHZ = the
  real DSI clock (lane rate / 2). Allow-list classes. Gate and reverse rule unchanged.
- How it knows dock mode: a strap on the dock read through a SMARC pin, or a build flag. [J, pick one]

**Bootloader.** Anti-rollback (monotonic minimum version). A dock-aware build never toggles PHONE_PWR_EN (it is on
SLEEP_N, which the bootloader does not touch; keep it that way).

**Video card firmware (STM32G0B1).**
- CARD_READY gated on VIDEO_VALID and a timing window (pixel clock within a few percent of the panel mode [J], from
  the counter or 941AS status registers [verify which signal the card can measure on the serializer side]).
- New: USB device stack with a **HID digitizer** (direct touch, contact count, logical range 1080 x 1920) plus
  optional raw-touch vendor interface; **no** DFU or update interface on USB.
- New: driver for the ICC touch IC over the 941AS I2C pass-through, once T7 identifies it.
- CSI off with a phone.

**Bridge and PD firmware.** LT7911D (Lontium tool): DP RX with external PD, 4 lanes, DPCD capped at HBR, DSI port
A 4 lanes **non-burst with sync pulses**, continuous clock, exact panel timing, panel-only EDID, VIDEO_VALID GPIO.
TPS25763-Q1 (TI configuration tool): DRP, source 5 V / 3 A, UFP data role, DP sink (UFP_D, pin assignment C),
HPD RX on GPIO0, mux control, PR_Swap refused while PHONE_PWR_EN is low. Both flashed from programming pads in v1.
[J]

---

## 8. BOM cost estimate (per unit, batch of 50) [J unless a price is cited]

| Item | Cost | Notes |
| --- | --- | --- |
| LT7911D + crystal + 1.2/1.8/3.3 V regulators + SPI flash | $10-16 | LT7911D price not found |
| TPS25763-Q1 + buck-boost inductor and caps | $5-8 | no list price seen |
| TUSB1064-Q1 + AUX network | $2-4 | |
| 12 V input: fuse, ideal diode + OV FETs, TVS | $2-4 | |
| CH334P hub + CH343P + crystals | $1.5 | $0.40 hub (repo) |
| USB-C receptacle + ESD (incl. SBU) + CC isolation + AND gate | $3-4 | |
| Passives, connectors, programming pads | $3 | |
| PCB, 6-layer, SMARC size, hard-gold bevelled fingers | $8-15 | |
| JLC assembly | $6-10 | |
| **Dock module total ("CAN + video")** | **$40-65** | "CAN add-on" without video: about $22-32 (PD controller still needed for power) |
| Video card rev B | about $0 BOM | one trace and resistor; respin cost shared with the next card batch |
| Panel receptacle board + flex, cradle, USB-C 3.2 cable (<= 1 m) | $10-20 | |
| 12 V Y-lead with fuse | $3 | |
| Pixel 8a, refurbished | $215-300 | refurbished market price |

Against the SMARC build: dock module plus phone and mechanics comes to about **$270-390**, against **$95-165** for
the RK3568 module (docs/nova-design.md section 11), so about $130-220 more per unit. In return the phone brings
LTE, GPS, Google services, Widevine L1 and 7 years of updates.

---

## 9. Risks and test plan

**Top risks.** [J]
1. The Pixel will not drive a portrait 1080 x 1920 mode, or starts at 640x480 and will not leave it.
2. **Role flow:** the Pixel will not stay host and DP source while the dock powers it (DR_Swap or PR_Swap refused),
   or the TPS25763-Q1 cannot be configured for UFP data + source + DP sink.
3. **Lontium:** no datasheet/firmware for a small customer, or the LT7911D cannot do non-burst DSI or run with an
   external PD controller. Non-burst is a hard requirement of the card's DSI reference clock mode.
4. Failover depends on new card firmware (timing gate, VIDEO_VALID) and a card rev; until both exist the dock must
   not drive a car screen.
5. **Untrusted phone:** a stock Pixel with third-party apps and monthly OTAs. Mitigated by removing TX, pairing and
   update privileges (section 6), but driver-distraction compliance still rests on its kiosk policy.
6. Touch: card USB HID stack and ICC touch-IC driver are new work; Android may not map touch to the external
   display on a stock phone.
7. Phone heat in a parked car, and a loose plug in a moving car.

**Tests, in order.** Failover behaviour is measured on the bench first, not left to the car. No PCB is laid out
until T1-T4 pass.

| # | Test | Kit | Cost | Decides |
| --- | --- | --- | --- | --- |
| T1 | Pixel 8a (QPR3) into an off-the-shelf **LT7911D Type-C-to-MIPI board** with a portrait DSI panel. Portrait-only EDID. Does it light up, at what mode, can Settings pick 1080x1920, does it persist across replug, reboot and an OTA? **Also scope the DSI clock and lanes on unplug, on HPD loss and on a 640x480 start** (does the bridge stop the clock, free-run, or send black?), and check the DP link rate the phone trains at. | Pixel 8a, dev board + panel, scope | ~$250 | Risk 1; the unplug and wrong-mode rows of 6.5. |
| T2 | **PD role flow** on a TPS25763-Q1 EVM (or another DRP DP-sink controller) with a Power-Z KM003C inline, feeding the T1 board's DP. Try flow 1 (source + DR_Swap) and flow 2 (sink + PR_Swap). Check: phone stays host + DP source, charges at 5 V / 3 A, bypass at 80%, flat-battery start, **phone drain with CC open vs closed when the dock is unpowered**, cold-start time. | EVM, KM003C | ~$150 [verify EVM availability] | Risk 2; PD part choice. |
| T3 | **Lontium agent:** LT7911D datasheet, reference schematic, firmware tool, MOQ, stock, and written answers on: non-burst DSI with sync pulses; external PD with CC unused; DPCD link-rate cap; a GPIO for "MSA matches mode". | email | $0 | Risk 3. If no: TC358860 (if non-burst and margin are acceptable) or the DS90UB983-Q1 card route. |
| T4 | **Card failover bench:** a video card on the bench driven by the T1 board's DSI through a short adapter, with prototype card firmware (timing window + VIDEO_VALID input wired by hand). Unplug, kill the app, wrong mode, flap the plug 100 times; time each fallback and count relay cycles. | video card, adapter PCB | ~$30 | Risk 4; the whole 6.5 table before any car work. |
| T5 | Through a USB-C hub with display out: a CH343 serial dongle and a USB touchscreen. App opens the serial port; does the touchscreen land on the external display in mirror and desktop modes? | hub, dongle, USB touch panel | ~$40 | Risk 6. |
| T6 | Heat: phone at 45, 55, 60 C in a heat box, driving the display at 5 V / 3 A. | heat box | ~$30 | Risk 7, cut-off threshold. |
| T7 | First car with a video card: read panel timing with the card's pixel clock counter, identify the touch IC, then drive the real display through the card from the T1 board. | video card, car | - | Exact timing, touch IC. |
| T8 | Dock proto-1 (5 boards) with card rev B: full chain in the car, repeat T4's failure set plus reverse gear, ICC warning, power cut, cold start each morning for a week. | proto PCBs | ~$400 | Release to pilot. |

---

## 10. Open questions

1. Does the **Pixel 8a** get the QPR3 desktop session, or only mirror? (Presentation should work in either.)
2. Will the Pixel composer leave 640x480 for a portrait-only EDID, and does the Settings choice persist across
   reboots and OTAs?
3. Does the Pixel accept DR_Swap from a source-first dock (flow 1)? Does it accept PR_Swap (flow 2)? Flat battery?
4. Does the TPS25763-Q1 configuration allow UFP data role + source + DP sink, drive a TUSB1064-Q1, and refuse
   PR_Swap on a GPIO? What does it present on CC when unpowered?
5. LT7911D: non-burst DSI, external PD with CC unused, DPCD rate cap, MSA-valid GPIO (T3).
6. Which signal can the card MCU measure for the serializer-side timing window: its frequency counter, or 941AS
   status registers?
7. Is SMARC_SLEEP_N (PA12, S149) free and unpulled on the Nova Core, so it can be PHONE_PWR_EN?
8. Is the Nova Core's SW12 feed KL15-switched?
9. Can the panel receptacle and flex fit the enclosure?
10. Can the card prove liveness on the wire (rolling pixel marker) without new hardware? If not, is a later card
    rev with a pixel tap worth it?
11. Should the "CAN add-on" build (no video, no TX) ship on its own as a phone dashboard kit while video is proven?
    [J: yes, it carries little risk]
12. Card 2 / driver display: stays out of every Pixel build.

---

## Review changes (draft 1 -> draft 2)

**Electrical review, accepted:**
- B1: CH343P moved from SER2 (which reaches the nRF9151's UART through U501 A3/A4) to **SER0, P129/P130**
  (U501 A1/A2 -> supervisor PB6/PB7). Checked in hw/tools/design.py.
- B2: architecture A (LT7911D doing PD and sourcing the phone) **dropped**; the cited datasheet is the LT7911, not
  the LT7911D. A separate PD controller plus sink-side mux is now the baseline.
- B3: the PD controller owns VBUS. The supervisor-driven load switch and the separate buck are deleted; enable is
  PHONE_PWR_EN AND V5_GOOD in hardware; CC isolation added; no "buck on, PD off" state.
- B4: SBU -> TUSB1064-Q1 AUX crosspoint -> AC-coupled, biased AUX -> LT7911D; RX_HPD -> PD controller HPD RX;
  SBU ESD added.
- B5: DSI changed to **non-burst with sync pulses**, continuous clock, lane rate = 6 x PCLK; supervisor writes
  REG_DSI_CLK_MHZ. Checked against serdes.c and main.c.
- M1: touch listed as new card firmware (USB HID + touch-IC driver) with its own risk; Android port-association
  limit noted; vendor-interface fallback kept.
- M2: lay out for HBR2, cap DPCD at HBR; no receptacle-to-plug extension.
- M3, M4: CARD_READY gated on a timing window and a dock VIDEO_VALID line on LCD0_BKLT_EN / J11 pin 71; failover
  times corrected for the 20 ms card loop; the unplug row is marked [verify] and the 941AS lock wording fixed.
- M5: TPS65987D dropped (NRND, -10 to 75 C).
- M6: CC isolation when phone power is off or the dock is unpowered; PR_Swap blocked while PHONE_PWR_EN is low;
  drain measured in T2.
- M7: PHONE_PWR_EN no longer uses SMARC_PWRBTN_N (the bootloader presses it); it uses SMARC_SLEEP_N with a dock
  pull-down, so reset state = off.

**Electrical review, changed or rejected:**
- M5's suggested **TPS65994AD is rejected**: TI lists it as not recommended for new designs and as a DP *source*
  part only. **TPS25763-Q1** chosen instead (automotive, active, DP sink, 12 V buck-boost).
- B1's "1.8 V I/O" kept; no level change needed because the CH343P VIO runs at 1.8 V.

**Safety review, accepted:**
- A1: the in-dock Pixel has **no TX path** in v1; any future in-car command goes through the signed nRF path.
- A2: allow-list classes; the lock message never reachable from the in-car Pixel's key.
- A3: SER2 not connected, so no pairing from the phone; pairing needs a physical confirmation.
- A4: BOOT_ENTER and NL_CARD_BL (also found reachable, link.c) only in Park at speed 0; anti-rollback; dedicated
  phone-power line.
- A5: unit test that rejects unknown and TX-like types on the compute link.
- A6: hub ports 3-4 DNP; card USB HID-only; ROM DFU blocked.
- B1: heartbeat extended with a frame counter and display ID.
- B2, B3: card timing gate; unplug behaviour measured on the T1 rig.
- B4: 5 s hysteresis, relay-cycle counting, cradle, panel socket, strain relief.
- B5: "new phone build is a safety non-event" via the card gate; canary phone; build fingerprint hold-off.
- B6 (cold start): no-timeout stock-until-ready rule; cold-start and flat-battery tests in T2/T8.
- Content while driving and ICC warnings: inherited warning -> stock rule; kiosk app allow-list, with its limit
  stated.
- Test plan: failover measured on the bench (T1, T4) before any car work.

**Safety review, partly rejected:**
- B1's stronger idea (card verifies a rolling pixel marker on the wire) is **not in v1**: the card has no access to
  pixel data on the DSI/serializer side, so it needs new hardware. Kept as open question 10.

**Not seen:** the electrical review text we received stopped partway through M7 (items after M7, if any, were not
seen), and the safety review stopped partway through B6. M7 and B6 were addressed from what was visible.
