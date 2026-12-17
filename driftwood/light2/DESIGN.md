# Driftwood Buoy 2 (internal name: Nova Light 2): design plan

Status: plan 2026-12-15; **schematic rev A generated 2026-12-15** (`hw/nova-light-2.kicad_sch`, ERC 0/0, see
Section 14 for what changed against this plan). No layout yet; nothing is built or ordered.
Successor to Nova Light v0.2 (`../light/`, ordered, unchanged). Everything for this board lives in
`light2/`. `light/`, `fw/` and `android/` are read only.

Names: silkscreen and title block say **Driftwood Buoy 2** (with "Nova Light 2 rev A" in small text).
Machine identifiers are not renamed (`nrf-light` release target, `kind: "light"` check-in, the
`fw/nrf` Light build, the `ocean-live-device` names inside `light/`). New files for this board use
the project name `nova-light-2`.

Markers, as in v0.2: **UNVERIFIED** = not confirmed from a primary source, check before layout or
on the bench. **Judgement** = a starting value I chose. Prices and stock are LCSC/JLC figures read on
2026-12-15 (jlcsearch API and LCSC product pages); "stock n/r" means the query returned no stock
figure. Prices are per part at the 100-piece break unless noted.

---

## 1. Requirements and how they are met

| # | Owner requirement | Plan |
|---|---|---|
| 1 | 8 CAN FD channels, all TX-capable and fitted, silent by default, ESD at the connector, no termination, CAN domain off while the car sleeps | 8 identical channels: MCP2518FD + CA-IF1051VS (silent pin S) + 40 MHz crystal + NUP2105L ESD. TXCAN wired straight to TXD (no links). S pulled high (silent) and driven only by the controller's own GPIO0 (v0.2 map rev C scheme). No 120 Ω anywhere. CAN rails come from a switched "awake" buck plus the v0.2 Q4/Q5 switch; off through reset (Section 6) |
| 2 | nRF9151, LTE-M/NB-IoT + **GNSS**, nano-SIM, U.FL | nRF9151 kept (same SiP, same firmware family). LTE U.FL J1, **GNSS U.FL J2** (new: v0.2 had no GNSS) with a switched active-antenna bias, nano-SIM J3 as v0.2 |
| 3 | Wi-Fi from a pre-certified module, own U.FL, power-gated to ~0 µA, Zephyr/NCS support, reflashable over the same USB-C | **ESP32-C3-WROOM-02U-N4** (U.FL on the module, FCC/CE modular), ESP-AT over UART with RTS/CTS to the nRF9151 (Zephyr `espressif,esp-at` driver). Own buck (SY8089) with EN = off → ~0 µA. Reflashed over USB-C through the RP2040 (second CDC port, esptool auto-reset). Decision in Section 3 |
| 4 | USB-C only programming via an on-board RP2040 running debugprobe, isolated with no cable, USB may power the board for flashing | USB-C (16P, 5.1 k CC, USBLC6 ESD) → RP2040 + W25Q16 + 12 MHz crystal + own XC6206 LDO from VBUS only. GP2 SWCLK, GP3 SWDIO, GP1 nRESET, GP4/GP5 UART to the nRF. All RP2040↔target lines pass an SN74CBTLV3245A FET bus switch powered **only** from the RP2040 rail (Ioff, off when unpowered); ESP EN/BOOT via open-drain 2N7002s. USB feeds the board through two TPS2116 power muxes (reverse blocking, no backfeed). TC2030-IDC-FP (legged) footprint kept for the nRF as emergency backup, nothing fitted (Sections 7, 8) |
| 5 | Pin budget, every pin documented | Two SPI buses (4 controllers each), per-bus INT through an SN74HC21 AND gate. 31 of 32 nRF GPIOs used, 1 free (schematic: P0.23 now switches the GNSS bias, Section 14). Full nRF9151 and RP2040 maps in Section 5 |
| 6 | Positive-latch harness, 12 V, 2 GND, 8 CAN pairs, input chain sized for the new load | **Two JST GH 10-way** (SM10B-GHS-TB, J5A = CH1-4, J5B = CH5-8; schematic refs **J5** and **J7**, Section 14), each with +12 V and GND. A 20-way single-row GH does not exist (GH single row stops at 15); the dual-row GH-DS 20-way has no KiCad footprint and only 742 in stock (Section 9). Input chain as v0.2 with a 1.1 A / 48 V PTC |
| 7 | Compact, 4 holes, edge connectors, 4 layers, JLC rules | **100 × 70 mm** target, 4 × M3 holes, J5A/J5B left edge, USB-C bottom edge, LTE U.FL right edge, GNSS U.FL top edge, Wi-Fi module U.FL on the bottom-right edge. JLC04161H-7628, v0.2 rules and net classes (Section 11) |
| 8 | Safe defaults | Every switch defaults off through pull-downs; every transceiver silent through its own pull-up; the controller pin that releases S is an input after any reset; Wi-Fi, GNSS bias and the programmer side off (Section 6.4) |

---

## 2. Architecture (text block diagram)

```
J5A pin1 (+12V) ─┐
J5B pin1 (+12V) ─┴─> OBD12 ─> R8 0R sleep link (TP1/TP2) ─> F1 PTC 1.1A/48V ─> D1 SMCJ28CA TVS
                                                                   │
                     Q1 HL2309 reverse P-FET (D2 15V zener, R3 1M) ─> C32 / FB2 / C1 pi filter ─> VBAT_P
                                                                   │
        ┌──────────────────────────────────────────────┬───────────┴──────────────────────────┐
        v                                              v                                      v
 U1 LMR36506R5 5.0V 0.6A (always on)        U5 LMR38020 5.0V 2A 2.2MHz SS          Q2/Q3 switched divider
 5V0_AO                                     EN = CAN_PWR_EN OR WIFI_PWR_EN (D3)    R1 160k/R2 20k -> AIN7
        │                                   5V_AWAKE (off while the car sleeps)
        v                                       │            │                 │
 U6 TPS2116 mux: IN1 5V0_AO, IN2 VBUS           │      Q4 AO3401A        U9 TPS2116 mux: IN1 5V_AWAKE, IN2 VBUS
        │                                       │      (Q5, slew RC)          │
 5V_SYS ├─ FB1 ─> nRF9151 VDD (VDD_SIP)         │            v           5V_WIFI ─> U10 SY8089 ─> 3V3_WIFI
        └─ U2 XC6206 ─> 3V3 (VDD_GPIO,          │        5V_CAN (8 x transceiver VCC)   EN = WIFI_PWR_EN OR
              GNSS bias, pull-ups)              v                                         RP_WIFI_REQ (D4)
                                         U7 SY8089 EN=CAN_PWR_EN ─> 3V3_CAN                │
                                         (8 x MCP2518FD, VIO, flash, HC21)                 v
                                                                                 U20 ESP32-C3-WROOM-02U
 nRF9151 (U3) ─ SPIM2 bus A ──> CH1-CH4 MCP2518FD + U15 log flash                 (U.FL on module)
              ─ SPIM3 bus B ──> CH5-CH8 MCP2518FD                                 AT UART1 (IO4-7) <─> U21/U22
              ─ INT_A / INT_B <── U11 SN74HC21 (4-input AND per bus)                  LVC2G34 buffers <─> nRF UARTE1
              ─ UARTE1 (TX RX RTS CTS) ─> U21/U22 (powered from 3V3_WIFI) ─> ESP
              ─ UARTE0 debug ─┐
              ─ SWD, nRESET ──┼─> U33 SN74CBTLV3245A bus switch (VCC = 3V3_PROG) <─ RP2040 GP1-5
              ─ ANT ─> J1 U.FL LTE                                                ESP UART0 (IO20/21) <─> GP12/13
              ─ GPS ─> J2 U.FL GNSS (bias via Q6, COEX0)                          ESP EN / IO9 <─ Q30/Q31 <─ GP14/15
              ─ SIM ─> J3 nano-SIM
              ─ TC2030-IDC-FP J4 (no part, emergency SWD)

 USB-C J6 ─> U34 USBLC6 ─> RP2040 U30 (+U31 W25Q16, Y30 12 MHz) ; VBUS ─> U32 XC6206 ─> 3V3_PROG
          VBUS ─> U6 IN2, U9 IN2 (reverse-blocking muxes) ; VBUS ─> R/R divider ─> nRF VBUS_DET
```

Per CAN channel (n = 1..8, refs n01-n09):

```
J5x CANn_H/L ─ Dn01 NUP2105L ─ Un02 CA-IF1051VS (CANH 7, CANL 6) ─ RXD ─> Un01 RXCAN
                                    TXD <─ Un01 TXCAN (direct), Rn06 10k pull-up to VIO
                                    S   <─ Rn07 10k pull-up to 3V3_CAN (silent) + Rn08 1k from Un01 GPIO0 (pin 9)
                                    VCC = 5V_CAN, VIO = 3V3_CAN
Un01 MCP2518FD: Yn01 40 MHz + Cn01/Cn02 10 pF; nCS <─ Rn03 1k (+Rn04 10k pull-up) <─ nRF CANn_CS;
                SDO ─ Rn09 33R ─> bus MISO; SCK/SDI <─ bus (330R series at the nRF, one pair per bus);
                INT (pin 4) ─> U11 input; CLKO (3) and INT1/GPIO1 (8) not connected.
```

---

## 3. Wi-Fi decision

| Criterion | nRF7002-based | **ESP32-C3-WROOM-02U-N4 (chosen)** | ESP32-C3-MINI-1U / C6-MINI-1U |
|---|---|---|---|
| Pre-certified module with U.FL | nRF7002 is a companion IC; certified modules exist (third-party), but none at LCSC/JLC (jlcsearch "nRF7002", "AN7002": no results). Chip-down needs RF layout: excluded by the requirement | Yes: Espressif modular approval, U.FL on the module (antenna must be a type Espressif lists, **UNVERIFIED** which) | Not at LCSC: jlcsearch finds MINI-1 (PCB antenna) only, no MINI-1U, no C6-MINI-1U/WROOM-1U |
| JLC stock / price | n/a (Global Sourcing, ~$5-10, **UNVERIFIED**) | C2926676, 4,813 in stock, $2.24 @100 (Extended), -40 to +105 °C | — |
| RF layout on our board | none (module) or full (chip) | none (U variant: no antenna keep-out on our board) | — |
| Zephyr / NCS | nRF70 driver runs the Wi-Fi stack and supplicant on the host. NCS documents nRF91 + nRF7002 mainly for Wi-Fi scan positioning; full STA with the nRF9151 as host would need ~100+ kB flash and tens of kB RAM (**UNVERIFIED**), which does not fit beside the Light flash map (352 kB image slots, `pm_static_light.yml`) | Zephyr `drivers/wifi/esp_at` (`espressif,esp-at`, UART, offloaded TCP/IP: little nRF RAM). Fallback if it clashes with the nRF91 socket offload: drive ESP-AT's own HTTP/TCP AT commands from the app, like the modem AT layer (**risk, firmware**) | same as left |
| Power gating to ~0 µA | yes (BUCKEN/IOVDD) | own SY8089 buck, EN low: shutdown ≤ 1 µA (**UNVERIFIED** figure), I/O isolated by buffers powered from the same rail | same |
| Firmware update over the same USB-C | patches live in nRF flash: updated with the nRF image | ROM serial bootloader on UART0 (IO20/21): RP2040 bridges it as a 2nd CDC port with esptool DTR/RTS → EN/IO9. ESP's native USB (IO18/19) also on test pads as emergency path. In the field: ESP-AT OTA over Wi-Fi (**UNVERIFIED** for the chosen AT build) | same |

**Chosen: ESP32-C3-WROOM-02U-N4.** It is the only U.FL, pre-certified Wi-Fi module with real JLC stock,
it is cheap, it needs no RF layout, it offloads TCP/IP so the nRF9151 keeps its RAM/flash for the
existing Light firmware, and its ROM bootloader can be reached through the RP2040. Size cost:
18 × 20 mm. KiCad has the footprint (`RF_Module:ESP32-C3-WROOM-02U`) and symbol (`RF_Module:ESP32-C3-WROOM-02`).

ESP pins used (ESP-AT default pins for ESP32-C3: AT UART TX IO7, RX IO6, CTS IO5, RTS IO4; log/download
UART0 TX IO21, RX IO20. **Verify against the ESP-AT docs for the AT version flashed**; the AT pins can
be changed in the AT factory parameters if needed):

| ESP pin | Net | Goes to |
|---|---|---|
| 3V3 | 3V3_WIFI | U10 SY8089 out, 10 µF + 100 nF at the pin |
| EN | ESP_EN | 10 k to 3V3_WIFI + 1 µF to GND (Espressif RC); Q30 drain (RP2040 reset) |
| IO9 | ESP_IO9 | 10 k to 3V3_WIFI (boot from flash); Q31 drain (RP2040 download mode) |
| IO8, IO2 | strap | 10 k to 3V3_WIFI each (IO8 must be 1 for serial download; IO2 kept high). **Verify against the module datasheet** |
| IO6 / IO7 | ESP_AT_RX / ESP_AT_TX | U21 out / U22 in (to nRF P0.26 / P0.27) |
| IO5 / IO4 | ESP_AT_CTS / ESP_AT_RTS | U21 out / U22 in (to nRF P0.28 / P0.29) |
| IO20 / IO21 | ESP_U0RXD / ESP_U0TXD | U33 bus switch → RP2040 GP12 (TX) / GP13 (RX) |
| IO18 / IO19 | ESP_USB_DN / ESP_USB_DP | TP20/TP21 only (emergency native-USB flashing with a pigtail) |
| IO0, IO1, IO3, IO10 | — | not connected |
| GND, EPAD | GND | |

---

## 4. Power tree and current budget

### 4.1 Rails

| Rail | Source | Feeds | Off when |
|---|---|---|---|
| OBD12 → VBAT_P | J5A.1 + J5B.1 through R8, F1, D1, Q1, pi filter | U1, U5, divider | never (battery) |
| 5V0_AO | U1 LMR36506R5RPER (fixed 5 V, 0.6 A, PFM) | U6 IN1 | 12 V absent |
| 5V_SYS | U6 TPS2116 (IN1 = 5V0_AO priority, IN2 = VBUS) | nRF VDD via FB1 (VDD_SIP), U2 | both absent |
| 3V3 (VDD_GPIO) | U2 XC6206P332MR-G (1 µA Iq) | nRF VDD_GPIO, SIM pull-ups, GNSS bias switch, divider pull-ups | — |
| 5V_AWAKE | U5 LMR38020SDDAR (adjustable 5.0 V, 2 A, RT for 2.2 MHz, spread spectrum) EN = CAN_PWR_EN OR WIFI_PWR_EN via D3 BAT54C, 100 k to GND | Q4, U7, U9 IN1 | car asleep (EN low) |
| 5V_CAN | Q4 AO3401A from 5V_AWAKE (Q5 2N7002 driver, R20 47 k / C30 10 nF slew as v0.2) | 8 × transceiver VCC | CAN_PWR_EN low |
| 3V3_CAN | U7 SY8089AAAC from 5V_AWAKE, EN = CAN_PWR_EN | 8 × MCP2518FD, 8 × VIO, S/TXD/CS pull-ups, U15 flash, U11 | CAN_PWR_EN low |
| 5V_WIFI | U9 TPS2116 (IN1 = 5V_AWAKE, IN2 = VBUS) | U10 | both absent |
| 3V3_WIFI | U10 SY8089AAAC, EN = WIFI_PWR_EN OR RP_WIFI_REQ via D4 BAT54C, 100 k to GND | U20 ESP, U21/U22 buffers, ESP strap pull-ups | EN low |
| VBUS | USB-C J6 (after U34) | U32, U6 IN2, U9 IN2, VBUS_DET divider | no cable |
| 3V3_PROG | U32 XC6206P332MR-G from VBUS only | RP2040, U31 flash, U33 VCC, D30 LED | no cable |

Why two 12 V bucks: the v0.2 LMR36506R5 is the reason the sleep floor is ~13-15 µA; a 2 A part with
a 26-40 µA operating Iq (LMR36520/LMR38020, TI product pages) would break the 20 µA limit. So the
proven always-on buck stays for the nRF9151 only, and everything that only runs while the car is
awake (CAN, Wi-Fi when on 12 V) comes from a second buck that is shut down while the car sleeps.
LMR38020 rather than LMR36520: the LMR36520ADDAR is fixed 400 kHz (harmonics in the AM band; its
2.1 MHz variant has 1 piece in stock), while the LMR38020 sets 200 kHz-2.2 MHz with an RT resistor and
has spread spectrum (S variant), 80 V input, 15,667 in stock.

USB power path (requirement 4): VBUS only reaches the board through U6/U9 (TPS2116, reverse-current
blocking, IN1 priority) and the RP2040 LDO. Nothing can push current back into VBUS (host), into
5V0_AO / 5V_AWAKE (buck outputs) or, through them, into VBAT_P and the harness. With 12 V present the
muxes take IN1 and USB only feeds the RP2040. The TPS2116 priority threshold is set with a divider on
PR1 from IN1 (high values, e.g. 1 M / 330 k: ~3.8 µA at 5 V only on the always-on U6; **check against
the TPS2116 datasheet: the threshold, whether PR1 may tie to IN1 directly, and its own Iq**). On U9 the
divider sits on 5V_AWAKE and draws nothing while the car sleeps.

**Not supported on USB-only power** (document on the silk and in the bring-up notes): LTE transmit
(the modem stays in CFUN=4/0 when VBAT_SENSE < 9 V; firmware rule) and the CAN side (5V_AWAKE needs
12 V, so CAN_PWR_EN does nothing; firmware must also not drive the CAN SPI pins then). The ESP may be
powered from USB for flashing; Wi-Fi TX on USB power works electrically (~0.4 A peak) but is not a
supported mode.

### 4.2 Sleep floor (car asleep, no USB cable), from 12.6 V

| Item | Current | Basis |
|---|---|---|
| v0.2 floor (LMR36506R5 no-load, nRF9151 PSM, XC6206, leakage) | 13-15 µA | v0.2 design 5.1 |
| U6 TPS2116 Iq on IN1 + PR1 divider, referred to 12.6 V at ~60 % light-load efficiency | ~1.5-2.5 µA | TPS2116 Iq ~1.3 µA typ (**UNVERIFIED**) + ~3.8 µA divider at 5 V |
| U5 LMR38020 in shutdown (EN low) | ~1-3 µA | **UNVERIFIED**, datasheet ISD; measure |
| U7, U10 SY8089 with EN low and VIN = 0 | 0 | 5V_AWAKE is 0 V |
| U33 bus switch, U21/U22, U11 unpowered: Ioff leakage | typ nA (max spec up to 10 µA per device, **check**) | target < 1 µA in total |
| D3/D4 reverse leakage, VBUS_DET divider | ~0 | 0 V across them |
| GNSS bias switch Q6 off | < 0.1 µA | |
| **Total** | **~16-20 µA** | **Design limit 20 µA: tight; measure at TP1/TP2. Fallback: drop the PR1 divider (tie per datasheet) and use a lower-Iq mux, or gate U5's VIN** |

### 4.3 Awake budgets (datasheet figures, not measured)

| Case | 5V_AWAKE | 5V_SYS (nRF side) | From 12.6 V |
|---|---|---|---|
| Car awake, 8 ch listen-only, Wi-Fi off, LTE idle | 3V3_CAN: 8 × 15 mA + VIO/pull-ups ≈ 122 mA @3.3 V → ~90 mA @5 V; 5V_CAN: 8 × 0.7 mA = 6 mA. **~100 mA typ, ~140 mA max** (8 × 20 mA controllers) | nRF idle ~3-10 mA | **~45 mA typ, ~65 mA max** |
| + one CAN channel transmitting (dominant held) | +40 typ / +70 max mA per channel | | +~20-30 mA per channel |
| Worst case: all 8 dominant at the same instant | 20 + 560 + 117 ≈ 0.70 A | | |
| LTE TX peak | | ~0.3 A (**UNVERIFIED**, v0.2 5.5) | |
| Wi-Fi TX peak (ESP32-C3 ~350 mA @3.3 V, Espressif figure 345 mA on the LCSC listing) | +~260 mA | | |
| Wi-Fi connected, idle (DTIM) | +~15-30 mA (**UNVERIFIED**) | | |
| **Absolute worst** (8 dominant + Wi-Fi TX + LTE TX + GNSS) | ~0.96 A (LMR38020: 2 A) | ~0.33 A (LMR36506: 0.6 A) | **~0.6 A at 12.6 V, ~0.83 A at 9 V** |
| USB-only: RP2040 + nRF idle | | | VBUS ~30-45 mA |
| USB-only: flashing the ESP | | | VBUS ~110-150 mA |
| USB-only: Wi-Fi TX peak (not a supported mode) | | | VBUS ~0.4 A (USB 2.0 limit 0.5 A) |

Fuse: F1 = 1812L110/48QR (1.1 A hold / 2.2 A trip at 23 °C, 48 V, C19723490, $0.06, 36,673 in stock).
PTC hold current derates with temperature (roughly 0.7 × at 85 °C, **UNVERIFIED** for this part), so
the absolute worst case at 9 V and 85 °C can trip it. That case needs all 8 buses dominant at once
plus both radios at peak; realistic awake current is 50-300 mA. Firmware: do not run Wi-Fi TX and
LTE TX bursts at the same time if avoidable. JST GH contacts: 1 A each, 12 V enters on two pins.

---

## 5. Pin maps

### 5.1 nRF9151 (U3), map "L2 rev A"

nRF9151 serial instances: **UARTE0** = debug UART to the RP2040, **UARTE1** = ESP-AT, **SPIM2** = CAN
bus A (CH1-4 + log flash, as v0.2), **SPIM3** = CAN bus B (CH5-8). No TWIM is left (the v0.2 DNP
ADS1110 and its I2C are dropped). U3 sits as in v0.2 (rotated 90°): pins 61-80 face the CAN block
(left), 42-59 the top edge, 1-19 the SIM (bottom), 20-41 the right edge (ANT pin 35).

| GPIO | Pin | Side | Net | Dir | Notes |
|---|---|---|---|---|---|
| P0.00 | 56 | top | DBG_TXD | out | UARTE0 TX → U33 → RP2040 GP5 (debugprobe UART RX). Was I2C_SDA |
| P0.01 | 57 | top | DBG_RXD | in | UARTE0 RX ← U33 ← RP2040 GP4. Was I2C_SCL |
| P0.02 | 58 | top | MEAS_EN | out | 12 V divider switch (as v0.2), R9 pull-down |
| P0.03 | 59 | top | CAN_PWR_EN | out | Q5/Q4 (5V_CAN), U7 EN (3V3_CAN), D3 → U5 EN. R16 100 k pull-down: off through reset (as v0.2) |
| P0.04 | 61 | left | SPIA_SCK | out | SPIM2, R23 330 Ω at the nRF |
| P0.05 | 62 | left | SPIA_MOSI | out | SPIM2, R24 330 Ω |
| P0.06 | 63 | left | FLASH_CS | out | U15, R26 1 k + R27 10 k pull-up to 3V3_CAN (as v0.2) |
| P0.07 | 64 | left | CAN1_CS | out | 1 k + 10 k pull-up |
| P0.08 | 67 | left | SPIA_MISO | in | SPIM2; each controller SDO through 33 Ω |
| P0.09 | 68 | left | CANA_INT | in | U11A output (low = any of CH1-4 interrupting) |
| P0.10 | 69 | left | CAN2_CS | out | |
| P0.11 | 70 | left | CAN3_CS | out | |
| P0.12 | 72 | left | CAN4_CS | out | |
| P0.13 | 73 | left | CAN5_CS | out | (AIN0 not needed) |
| P0.14 | 74 | left | CAN6_CS | out | |
| P0.15 | 75 | left | CAN7_CS | out | |
| P0.16 | 77 | left | CAN8_CS | out | |
| P0.17 | 78 | left | SPIB_SCK | out | SPIM3, R25 330 Ω |
| P0.18 | 79 | left | SPIB_MOSI | out | SPIM3, R29 330 Ω |
| P0.19 | 80 | left | SPIB_MISO | in | SPIM3 |
| P0.20 | 2 | bottom (corner next to 80) | VBAT_SENSE | AIN7 | 12 V divider (moved from AIN6/P0.19). Firmware overlay changes AIN6 → AIN7 |
| P0.21 | 5 | bottom | CANB_INT | in | U11B output (CH5-8) |
| P0.22 | 6 | bottom | VBUS_DET | in | VBUS → 100 k / 100 k divider (2.5 V), 0 µA without a cable |
| P0.23 | 8 | bottom | GNSS_ANT_EN | out | Q7 → Q6 active-antenna bias (schematic rev A; replaces COEX0, Section 14). R67 100 k pull-down |
| P0.24 | 11 | bottom | free | | TP30 (test pad, net NRF_P024) |
| P0.25 | 12 | bottom | SIM_DET | in | as v0.2 (pull-up only while checking) |
| P0.26 | 44 | top | ESP_TXD | out | UARTE1 TX → U21 → ESP IO6 |
| P0.27 | 45 | top | ESP_RXD | in | UARTE1 RX ← U22 ← ESP IO7 |
| P0.28 | 47 | top | ESP_RTS | out | UARTE1 RTS → U21 → ESP IO5 (CTS) |
| P0.29 | 48 | top | ESP_CTS | in | UARTE1 CTS ← U22 ← ESP IO4 (RTS) |
| P0.30 | 49 | top | WIFI_PWR_EN | out | D4 → U10 EN, D3 → U5 EN; 100 k pull-downs at the EN nodes: off through reset |
| P0.31 | 50 | top | LED_N | out | D6 status LED (fitted now), 1 k to 3V3, active low |
| COEX0 | 52 | top | not connected | | Schematic rev A: the bias moved to P0.23 (COEX supply/behaviour on the nRF9151 unverified, Section 14) |
| GPS | 42 | top/right corner | GPS_RF | RF | 50 Ω CPWG → DC block → J2 U.FL (Section 10) |
| ANT | 35 | right | ANT_RF | RF | as v0.2: pi match (C19/C20 DNP, R11 0 Ω) → J1 |
| SWDCLK / SWDIO / nRESET | 3 / 4 / 9 | bottom | SWDCLK / SWDIO / NRESET | | J4 TC2030-FP and U33 (RP2040). R19 10 k NRESET pull-up as v0.2 |
| ENABLE, DEC0, VDD, VDD_GPIO, SIM_* | as v0.2 | | | | unchanged from v0.2 `nrf_pins` |

31 of 32 GPIOs used; P0.24 free on TP30 (schematic rev A). Swap rule for layout: CS lines may be permuted
among pins 61-80 to untangle routing, but the table above, `gen_schematic.py` `nrf_pins` and this
document must be changed together (v0.2 lesson, map revs B/C).

Firmware consequences (for whoever ports `fw/nrf` later; `fw/` is not touched here): new board overlay
(two SPI buses, per-bus INT that needs a CiINT scan of 4 controllers, 8 CS GPIOs, UARTE0 logs, UARTE1
+ `espressif,esp-at` with `power-gpios` = P0.30, VBAT on AIN7, VBUS_DET, LED); the IOCON write guard
changes from "never release S" to a controlled TX path; the v0.2 back-power rule (disconnect every
CAN pin before CAN_PWR_EN low) now covers both buses and all 9 CS lines; the UARTE1 pins are set to
disconnected before WIFI_PWR_EN goes low.

### 5.2 RP2040 (U30)

Stock Raspberry Pi `debugprobe_on_pico.uf2` pins: SWCLK GP2, SWDIO GP3, UART1 TX GP4 / RX GP5, LED GP25;
target reset on GP1 needs the build option `PROBE_PIN_RESET 1` (off in the stock build; SWD flashing
of the nRF9151 works without it). Our fork ("Driftwood probe") adds the ESP bridge.

| GPIO | Net | Through | Target | Notes |
|---|---|---|---|---|
| GP1 | PROG_NRESET | U33 ch3 | nRF nRESET | fork / build option |
| GP2 | PROG_SWCLK | U33 ch1 | nRF SWDCLK | stock debugprobe |
| GP3 | PROG_SWDIO | U33 ch2 | nRF SWDIO | stock debugprobe |
| GP4 | PROG_UART_TX | U33 ch4 | nRF P0.01 DBG_RXD | stock debugprobe CDC UART |
| GP5 | PROG_UART_RX | U33 ch5 | nRF P0.00 DBG_TXD | stock debugprobe CDC UART |
| GP12 | ESP_FLASH_TX (UART0 TX) | U33 ch6 | ESP IO20 U0RXD | fork: 2nd CDC port |
| GP13 | ESP_FLASH_RX (UART0 RX) | U33 ch7 | ESP IO21 U0TXD | fork |
| GP14 | ESP_EN_PULL | Q30 2N7002 gate (100 k to GND) | ESP EN (drain) | high = hold ESP in reset. esptool RTS |
| GP15 | ESP_BOOT_PULL | Q31 2N7002 gate (100 k to GND) | ESP IO9 (drain) | high = download mode at reset. esptool DTR |
| GP16 | RP_WIFI_REQ | D4 BAT54C anode | U10 EN | fork powers the ESP for flashing, even with a blank nRF |
| GP17 | ISO_OFF | U33 OE# (10 k to GND) | | low/pulled down = switch on (stock firmware works); fork drives high to isolate, e.g. while the ESP is unpowered |
| GP18 | WIFI_ON_SENSE | U33 ch8 | 3V3_WIFI via 100 k | fork drives GP12 only while this reads high (no back-powering the ESP) |
| GP25 | PROG_LED | D30 + 1 k | | debugprobe activity LED |
| USB_DP/DM | USB_D_P / USB_D_N | 27 Ω each, U34 | J6 | |
| XIN/XOUT | 12 MHz | Y30 X322512MSB4SI (C9002, Basic, CL 20 pF) + 2 × 33 pF + 1 k series on XOUT | | caps judgement for CL 20 pF; RP2040 hardware-design guide |
| QSPI | U31 W25Q16JVUXIQ | | | QSPI_SS: TP32 + TP33 (GND) to force BOOTSEL; blank flash boots to USB mass storage anyway |
| RUN | 10 k to 3V3_PROG + TP34 | | | |
| GP0, GP6-11, GP19-24, GP26-29 | free | | | GP0 to TP35 |

ESP flashing (document in `light2/hw/FLASHING.md` at bring-up): plug USB-C → two CDC ports appear.
Port 1 = nRF log UART (stock). Port 2 = ESP UART0. `esptool.py --port <port2> --before default_reset
write_flash ...`: the fork maps DTR → GP15 (IO9 low) and RTS → GP14 (EN low) with the classic
esptool two-transistor truth table, and raises RP_WIFI_REQ while port 2 is open. nRF flashing:
probe-rs or OpenOCD over CMSIS-DAP (`nRF9151_xxAA`), unchanged from `docs/light-bringup.md`.

---

## 6. CAN channel design

### 6.1 Parts per channel

| Ref | Part | LCSC | Stock | $ @100 | Notes |
|---|---|---|---|---|---|
| Un01 | MCP2518FDT-H/SL, SOIC-14 | C626759 | **592** (LCSC page) | 1.86 | **Stock covers 74 boards** (8 each). For more: JLC Global Sourcing or consigned reels (Microchip distribution). MCP251863 C5226885 has 0 stock and no external silent pin. No cheaper SPI CAN FD controller at LCSC (TCAN4551 $4.78). Symbol `Interface_CAN_LIN:MCP2517FD-xSL` (pin compatible, as v0.2) |
| Un02 | Chipanalog CA-IF1051VS, SOIC-8 | C5121952 | 12,374 | 0.29 | S pin 8 (high = silent), VIO pin 5. Drop-in alternates: SIT1051AT/3 C5382551 (4,263, $0.34), TJA1051T/3/1J C38695 (141,692, $0.42). Symbol `TJA1051T-3` |
| Yn01 | KYX K3A400000810, 40 MHz, 8 pF, 3225 | C18209102 | n/r | 0.046 | v0.2 part; Cn01/Cn02 10 pF C0G (C32949) |
| Dn01 | SZNUP2105LT1G, SOT-23 | C233494 | 172,865 | 0.052 | Replaces PESD1CAN (3,250 in stock = 400 boards at 8 each). Same pinout: 1/2 lines, 3 GND. Symbol `Power_Protection:NUP2105L` |
| Rn03 / Rn04 | 1 k CS series / 10 k CS pull-up to 3V3_CAN | C11702 / C25744 | Basic | | as v0.2 |
| Rn06 | 10 k TXD pull-up to VIO | C25744 | Basic | | keeps TXD recessive while the controller is in reset |
| Rn07 / Rn08 | 10 k S pull-up to 3V3_CAN / 1 k from Un01 pin 9 | C25744 / C11702 | Basic | | the v0.2 rev C silent scheme, now on all 8 |
| Rn09 | 33 Ω SDO series | C25105 | Basic | | |
| Cn03-Cn05 | 100 nF (controller VDD, transceiver VCC, VIO) | C1525 | Basic | | + 1 bulk 4.7 µF per bus |

Dropped against v0.2: TX links Rn05 (TX is fitted, TXCAN → TXD is a track), common-mode chokes Ln01 and
their 0 Ω bypasses (never fitted in v0.2; area), per-channel CAN test pads (probe at the ESD pads).

Shared per bus: R23/R24 (bus A) and R25/R29 (bus B) 330 Ω on SCK/MOSI at the nRF; U11 SN74HC21PWR
(C507237, 3,761 in stock, $0.33, dual 4-input AND, TSSOP-14, on 3V3_CAN) combines INT of CH1-4 → CANA_INT
and CH5-8 → CANB_INT; 10 k pull-ups on each controller INT (the pin is push-pull after reset, so the
pull-ups only matter while a controller is unpowered/absent: DNP-able). Symbol `74xx:74LS21` (same pinout).

### 6.2 Silent by default, TX by firmware

| Layer | All 8 channels |
|---|---|
| Physical TX path | TXCAN → TXD fitted (owner requirement: factory-fitted TX) |
| Transceiver | S held high by Rn07 = silent (transmitter off, receiver on). The only driver of S is Un01 GPIO0 through Rn08. IOCON after power-on and after the SPI RESET instruction: pin 9 = GPIO0, input, XSTBYEN = 0 (DS20006027A Register 3-2), so S stays silent through reset, brown-out, a hung controller and before firmware runs |
| Controller | MCP2518FD starts in Configuration mode, firmware puts it in Listen Only with SERR2LOM = 1 (as v0.2). It never ACKs or transmits until firmware selects Normal/CAN FD mode |
| Power | Whole CAN domain off while the car sleeps (Section 4.1) |
| Firmware release of TX | Firmware writes IOCON byte-wise (errata DS80000789 item 5: never a byte-2 write) to drive GPIO0 low for the duration of a transmit window, then high again; Rn07 pulls back to silent if the pin is made an input. The v0.2 write guard becomes a TX-window state machine (dev TX build design in `docs/light-tx-dev.md` already does this on CH1-3) |
| Transceiver limit | TXD dominant time-out (CA-IF1051) |

No termination: the board taps existing, already-terminated car buses; a 120 Ω here would change the
bus impedance. There is no termination footprint. Unpowered transceivers are passive on the bus
(datasheet leakage figure with VCC = VIO = 0, as v0.2: **bench test**).

### 6.3 Clocks and SPI

One 40 MHz crystal per controller (v0.2 reasoning: CLKO chaining is not guaranteed 45-55 % duty;
8 crystals cost $0.37). Each CLKO stays unconnected and is disabled at start (IOCON.SOF single-byte
write 0xE07 = 0x23, as v0.2). Two SPI buses at up to 8 MHz each: 5 loads on bus A (4 controllers + flash),
4 on bus B. Throughput estimate for 8 classic 500 kbit/s buses at 40 % load: ~12,000 frames/s ×
~24 SPI bytes ≈ 290 kB/s: one 8 MHz bus would carry it at ~30 % without overhead, but with register
polling and per-transfer gaps it gets close to the CPU and bus limit (judgement), so two buses (and the
controllers' acceptance filters) give margin and halve the bus capacitance.

### 6.4 Safe defaults at power-up (every reset)

| Signal | Default | By |
|---|---|---|
| CAN_PWR_EN | low → 5V_CAN, 3V3_CAN off, U5 off (if Wi-Fi also off) | R16 100 k, C30 holds Q4 off on hot-plug |
| WIFI_PWR_EN | low → 3V3_WIFI off | 100 k at U10 EN and U5 EN after the BAT54C ORs |
| Transceiver S (×8) | high = silent | Rn07; controller GPIO0 = input after reset |
| Transceiver TXD (×8) | high = recessive | Rn06 + transceiver internal pull-up |
| Controller mode | Configuration (no bus activity) | MCP2518FD reset state |
| GNSS antenna bias | off | COEX0 low, 100 k pull-down |
| MEAS_EN | off | R9 |
| Programmer side | unpowered without a cable; with a cable the RP2040 does not touch the nRF until a debugger connects | |
| ESP | unpowered | |

---

## 7. Isolation design (programmer and Wi-Fi)

| Boundary | Device | Behaviour with the far side unpowered |
|---|---|---|
| RP2040 ↔ nRF9151 (SWCLK, SWDIO, nRESET, DBG_TXD, DBG_RXD) and RP2040 ↔ ESP UART0 (2 lines) + WIFI_ON_SENSE | U33 **SN74CB3T3245PWR in the schematic** (C15298, $2.04, 3,110 in stock; the CBTLV passes only ~VCC−0.9 V, Section 14). Plan: SN74CBTLV3245APWR (8-bit FET bus switch, TSSOP-20, C7156, 2,166 in stock, $0.29), VCC = 3V3_PROG, OE# = GP17 with 10 k to GND | No cable: VCC = 0, the FET gates are at 0 V, the switch is open and both ports are in partial-power-down (Ioff). No path from the nRF pins into the unpowered RP2040 and its ESD diodes. **Check Ioff on the TI datasheet** (< 1 µA in total is the target). Pin 1 is NC on the CBTLV3245A (DIR on a '245): use a project symbol, not `74HC245` |
| RP2040 → ESP EN and IO9 | Q30/Q31 2N7002 (Basic C8545), gates 100 k to GND, drains on EN / IO9 | Pull-low only, no high drive: cannot back-power the ESP; gate at 0 V without a cable |
| RP2040 → U10 EN | D4 BAT54C (C181200 / C171429, $0.017) | Reverse biased when the nRF drives EN; no path into the RP2040 |
| nRF ↔ ESP AT UART (4 lines) | U21, U22 **SN74LVC2G34** dual buffers on 3V3_WIFI (C7394024 UMW, 38,429, $0.046; TI C347589, 16,894, $0.15) | ESP off → buffers unpowered: inputs from the nRF have Ioff (no current), outputs to the nRF are high-impedance. nRF firmware still disconnects its UARTE1 pins before WIFI_PWR_EN low |
| nRF ↔ CAN domain | none new (series resistors, firmware rule) | As v0.2 7.5: disconnect SCK/MOSI/MISO (both buses), 9 CS lines first, then CAN_PWR_EN low. Open item: an LVC buffer on the 9 CS + 2 SCK + 2 MOSI lines would make this hardware-enforced (6 × LVC2G34; adds ~$0.3 and area), decide at schematic review |
| USB VBUS ↔ board power | U6, U9 TPS2116 (reverse blocking) | No backfeed in either direction (4.1) |
| VBUS_DET | 100 k / 100 k from VBUS | No cable: node at 0 V, no current |

Extra sleep current with no cable: 0 by design (everything on the programmer side has VCC = 0 and
every crossing is a switch with Ioff, a diode or an NMOS gate at 0 V). Measure at bring-up with and
without the cable at TP1/TP2.

---

## 8. USB-C and RP2040 block

| Ref | Part | LCSC | JLC | Stock | $ @100 | Notes |
|---|---|---|---|---|---|---|
| J6 | USB-C 16P SMD, HRO TYPE-C-31-M-12 | C165948 | Ext | 156,890 | 0.13 | `Connector_USB:USB_C_Receptacle_HRO_TYPE-C-31-M-12`, symbol `USB_C_Receptacle_USB2.0_16P`. A6/B6 and A7/B7 joined. Shield to GND |
| R30/R31 | CC1/CC2 5.1 k | C25905 | Basic | | | sink, 500 mA default |
| U34 | USBLC6-2SC6 ESD (D+, D-, VBUS) | C2687116 | Ext | 132,598 | 0.039 | (ST C7519: $0.12) |
| R32/R33 | 27 Ω USB series | C138021 | Ext | 8,636 | 0.004 | or a Basic 27 Ω if JLC lists one |
| U32 | XC6206P332MR-G, 3V3_PROG | C5446 | **Basic** | 730,802 | 0.10 | VBUS-only. 1 µF in/out |
| U30 | RP2040 QFN-56 | C2040 | Ext | 43,514 | 0.76 | `Package_DFN_QFN:QFN-56-1EP_7x7mm_P0.4mm_EP3.2x3.2mm`, symbol `MCU_RaspberryPi:RP2040`. 6 × 100 nF IOVDD, 1 µF VREG_VIN, 1 µF on DVDD/VREG_VOUT, 100 nF USB_VDD/ADC_AVDD |
| U31 | W25Q16JVUXIQ 2 MB QSPI | C2843335 | Ext | 4,224 | 0.93 | `Winbond_USON-8-1EP_3x2mm`; symbol `Memory_Flash:W25Q16JVSS` (same pin numbers, EP unconnected). As on the Pico |
| Y30 | 12 MHz 3225, X322512MSB4SI | C9002 | **Basic** | 280,842 | 0.067 | + 2 × 33 pF (C1663 0603 Basic) + 1 k on XOUT |
| U33 | **SN74CB3T3245PWR** (schematic; plan SN74CBTLV3245APWR C7156) | C15298 | Ext | 3,110 | 2.04 | Sections 7, 14 |
| Q30, Q31 | 2N7002 | C8545 | Basic | | 0.018 | |
| D30 | green LED 0603 | (Basic green LED, e.g. C72043, check) | Basic | | | GP25 |
| J4 | Tag-Connect TC2030-IDC **FP (legged)** footprint, no part | — | — | | 0 | `Connector:Tag-Connect_TC2030-IDC-FP_2x03_P1.27mm_Vertical`: 3V3, SWDIO, NRESET, SWDCLK, GND; directly on the nRF side of U33. Emergency only |

Debug UART speed: 115200 default (debugprobe CDC follows the host's baud setting).

---

## 9. Harness pinout

Two JST GH 10-way right-angle SMD headers, **SM10B-GHS-TB** (C2683602, 35,022 in stock, $0.29, Ext),
KiCad `Connector_JST:JST_GH_SM10B-GHS-TB_1x10-1MP_P1.25mm_Horizontal`. Mating: GHR-10V-S housing +
SSHL-002T-P0.2 crimps (same crimps as v0.2), 26-28 AWG. 1 A per contact. MP tabs to GND.

| Pin | J5A (CH1-CH4) | J5B (CH5-CH8) |
|---|---|---|
| 1 | +12 V (OBD 16 / battery feed) | +12 V (second feed; may be left unconnected in the harness) |
| 2 | GND (chassis / OBD 4-5) | GND |
| 3 / 4 | CAN1_H / CAN1_L | CAN5_H / CAN5_L |
| 5 / 6 | CAN2_H / CAN2_L | CAN6_H / CAN6_L |
| 7 / 8 | CAN3_H / CAN3_L | CAN7_H / CAN7_L |
| 9 / 10 | CAN4_H / CAN4_L | CAN8_H / CAN8_L |

Both pin-1s join at OBD12 ahead of R8, so the board runs from either harness. Pin 2 (GND) sits
between +12 V and the CAN pairs. The bus on each channel is chosen in the harness (as v0.2);
suggested default harness: CH1 EV/OBD 6-14 or DLC1 1/2, CH2 Thermal (DLC1 3/4), CH3 Body (DLC1 9/10),
CH4 Inverter (DLC1 17/18), CH5 I-CAN1 (ICC A9/A16), CH6 I-CAN2 (ICC A17/A24), CH7-CH8 spare. Since every
channel can now transmit, which buses are wired is a harness and firmware policy decision (the
dev TX rules in `docs/light-tx-dev.md` exclude chassis, brake, ADAS and inverter networks).

Rejected: SM20B-GHDS-A-TF (dual-row GH 20-way, C595185: 742 in stock, $0.91, no KiCad footprint,
less common crimp housing); single-row GH-20 (does not exist; GH single row tops out at SM15B).

---

## 10. Remaining core parts (BOM by block)

| Ref | Role | Part | LCSC | JLC | Stock | $ @100 |
|---|---|---|---|---|---|---|
| R8 | sleep-current link 0 Ω 0603 | 0603WAF0000T5E | C21189 | Basic | | |
| F1 | PTC 1.1 A / 48 V, 1812 | 1812L110/48QR | C19723490 | Ext | 36,673 | 0.061 |
| D1 | TVS 28 V bidirectional 1.5 kW SMC | SMCJ28CA (R+O, v0.2) | C19077606 | Pref. | n/r | 0.11 | (alt. C408368, 12,366, $0.11) |
| Q1, D2, R3 | reverse P-FET 60 V, 15 V clamp, 1 M | HL2309 / BZT52B15 / 1 M | C28646263 / C22395570 / C26083 | Pref./Pref./Basic | | ~0.08 |
| C32, FB2, C1 (+C31 DNP) | pi filter | as v0.2 | C13585 / C1015 | Basic | | |
| U1, L1 | always-on buck 5.0 V 0.6 A + 10 µH | LMR36506R5RPER / YNR4030-100M | C2866484 / C340393 | Ext | 1,567 / n/r | 1.62 / 0.05 |
| U5 | awake buck, 2 A, 80 V, 2.2 MHz, SS | LMR38020SDDAR (SO-8 PowerPAD) | C3192337 | Ext | 15,667 | 1.50 |
| L2 | U5 inductor ~4.7 µH, ≥ 3 A sat, 4 × 4 mm | e.g. FHD4020S-4R7 / SMNR4020-4R7 (**pick at schematic**; value from the LMR38020 datasheet equations at 2.2 MHz) | TBD | Ext | | ~0.05 |
| U6, U9 | power mux | TPS2116DRLR (SOT-583) | C3235557 | Ext | 34,074 | 0.21 |
| U2 | 3V3 VDD_GPIO LDO | XC6206P332MR-G | C5446 | Basic | 730,802 | 0.10 |
| U7, U10 | 3V3 bucks (CAN, Wi-Fi), 2 A, EN | SY8089AAAC (SOT-23-5) | C78988 | Ext | 32,290 | 0.095 |
| L3, L4 | 2.2 µH 4 × 4 mm, 3.4 A | SMNR4020-2.2UH | C135262 | Ext | 146,799 | 0.048 |
| Q4, Q5 | CAN 5 V switch + driver | AO3401A / 2N7002 | C15127 / C8545 | Basic | 1,071,335 | |
| D3, D4 | EN OR diodes | BAT54C | C181200 | Ext | 81,568 | 0.017 |
| Q2, Q3, R1, R2, C9 | 12 V divider | as v0.2 (BSS84, 2N7002, 160 k / 20 k 0.1 %) | C7420340, C8545, C351679, C2692703 | Pref./Basic/Ext/Ext | | ~0.11 |
| U3 | nRF9151-LACA-R7 | not at LCSC | Global Sourcing / consigned | | $19.88 (DigiKey, v0.2 figure) |
| J1, J2 | U.FL (LTE, GNSS) | U.FL-R-SMT-1(80) | C88374 | Ext | 293,206 | 0.07 each |
| Q6, Q7, R, L5, C | GNSS active-antenna bias: SI2301 high-side (gate 100 k to 3V3, Q7 2N7002 from COEX0), 33 Ω current limit, 47 nH RF choke into the antenna side of a 100 pF DC block | SI2301CDS-T1-GE3 (C10487 Basic) / 2N7002 / 47 nH 0402 (**part to pick**, SRF > 2 GHz) | | Basic / Ext | | ~0.08 |
| J3 | nano-SIM push-push | SIM304-TZ7P | C36936580 | Ext | 4,640 | 0.11 |
| U15 | 8 MB log flash on 3V3_CAN, bus A | P25Q64SH-SSH-IT | C5263845 | Ext | 8,863 | 0.48 |
| U11 | INT AND | SN74HC21PWR | C507237 | Ext | 3,761 | 0.33 |
| U20 | Wi-Fi module | ESP32-C3-WROOM-02U-N4 | C2926676 | Ext | 4,813 | 2.24 |
| U21, U22 | ESP UART buffers | SN74LVC2G34DCKR (UMW) | C7394024 | Ext | 38,429 | 0.046 |
| D6 | nRF status LED | green 0603 | Basic | | | |
| H1-H4 | M3 holes 3.2 mm NPTH | | | | | |

GNSS front end: GPS pin 42 → 50 Ω CPWG (0.32/0.20 as v0.2 RF class) → 0 Ω/DNP pi-match pads → 100 pF DC
block → J2. The bias tee sits on the J2 side of the DC block, so the nRF pin never sees DC. Nordic's
nRF9151 GNSS guidance for an external LNA / active antenna and the COEX0 timing must be checked
before the schematic (**UNVERIFIED**). A passive antenna works with L5 left unfitted (L5 is fitted by
default; the 33 Ω limits a shorted antenna to ~0.1 A).

### 10.1 Cost estimate (per board, @100, LCSC parts)

| Block | $ |
|---|---|
| nRF9151 (DigiKey US, v0.2 figure) | 19.88 |
| 8 CAN channels (controllers $14.87, transceivers $2.32, crystals, ESD, passives) | ~18.2 |
| CAN shared (HC21, flash, 3V3_CAN buck, switch) | ~1.0 |
| Power (input chain, 2 × 12 V bucks, 2 × muxes, LDO, ORs) | ~4.3 |
| Wi-Fi (module, buck, buffers) | ~2.5 |
| USB-C + RP2040 programmer | ~2.8 |
| Connectors, SIM, U.FLs, GNSS bias, LEDs, misc passives | ~1.7 |
| **Total, priced parts** | **~$50** (v0.2 full board: $32.77) |
| JLC Extended types: ~30 × $3 per order | $9/board @10, $0.90 @100 |

Not included: PCB (4 layers, ~100 × 70 mm, ENIG), assembly, X-ray, Global Sourcing fees, antennas
(LTE, GNSS, Wi-Fi), harness, enclosure.

Stock risk to settle before any order: **MCP2518FD 592** (74 boards), TPS2116 fine, SN74HC21 3,761
(3,761 boards), SN74CBTLV3245A 2,166, ESP32-C3-WROOM-02U 4,813, LMR36506R5 1,567 (as v0.2).

---

## 11. PCB plan

### 11.1 Board and stackup

- **100 × 70 mm**, 1 mm corner radius, 4 × 3.2 mm NPTH (M3) at (4, 4), (96, 4), (4, 66), (96, 66).
  Courtyard estimate: 8 channels ~1,300 mm² (≈ 160 mm² each without CMC/test pads), core ~1,000 mm²,
  awake buck + 2 SY8089 + muxes ~230 mm², ESP module 360 mm², RP2040 block ~150 mm², USB-C + ESD ~80 mm²,
  2 × GH10 ~190 mm², GNSS/HC21/buffers ~90 mm²: **~3,400 mm² → ~49 % fill** (v0.2: 47 %). Fallback if
  routing fails: 110 × 75 mm. All SMD on the top side (single-sided assembly).
- Enclosure: the v0.2 Hammond 1591XXBBK (max PCB 106.9 × 56.4 mm) is too narrow; choose with the
  enclosure task (owner's task list #30). Keep the hole pattern a parameter (`HOLES` in `gen_pcb.py`).
- Stackup JLC04161H-7628 1.6 mm, ENIG, green mask (U3 0.10 mm webs), F.Cu signal / In1 solid GND /
  In2 power islands + GND / B.Cu signal, exactly as v0.2 (8.2, 14.2).
- Net classes: v0.2 classes plus: Power += 5V0_AO, 5V_SYS, 5V_AWAKE, 5V_WIFI, 3V3_WIFI, VBUS, 3V3_PROG,
  OBD12 (≥ 0.8 mm where possible, 12 V path); CAN pairs for n = 1-8 named **CANn_P / CANn_N** (KiCad
  diff-pair suffix; v0.2 lesson) at 0.20/0.45 mm; RF += GPS_RF, GPS_UFL (0.32 / 0.20 CPWG); new class
  USB: USB_D_P / USB_D_N, 90 Ω differential (compute width/gap with `impedance.py`, about 0.20/0.15 mm
  over In1, judgement), short run J6 → U34 → U30.

### 11.2 Placement (mm from top-left; x right, y down)

| Block | Where |
|---|---|
| J5A / J5B | left edge, centred y ≈ 18 and y ≈ 52, mating face on the edge, pin 1 (+12 V) at the top of each |
| ESD D101-D801 | one column right behind the connectors (x ≈ 9), each in line with its pair |
| CAN rows CH1-CH8 | 8 rows, pitch ≈ 7.8 mm (y ≈ 6-66), x ≈ 12-50: ESD → transceiver (rot 180, bus pins toward the ESD) → controller (rot 90, TXCAN/RXCAN toward the transceiver) → crystal → CS/SDO resistors toward U3. Bus A = rows 1-4 (top), bus B = rows 5-8 (bottom); U11 and the bus resistors between the rows and U3 |
| Input chain + U1 | along the top edge from J5A pin 1: R8/TP1/TP2 → F1 → D1 → Q1/D2/R3 → pi filter → U1 (x ≈ 52-70, y ≈ 2-10); J5B pin 1 joins OBD12 with a ≥ 0.8 mm track along the left edge |
| U5 awake buck + L2, U7 + L3, Q4/Q5 | top middle (x ≈ 52-70, y ≈ 10-18), feeding In2 islands 5V_AWAKE / 5V_CAN (under the transceiver column) / 3V3_CAN (under the controllers) |
| U3 nRF9151 | (75, 30), rotated 90° as v0.2: pins 61-80 face the CAN block, ANT faces the right edge |
| J1 LTE U.FL | right edge at U3's ANT, ~5 mm CPWG (v0.2 geometry) |
| J2 GNSS U.FL + bias | top edge above U3's GPS corner (x ≈ 85, y ≈ 3), CPWG ≤ 15 mm |
| J3 SIM | below U3 (SIM pins 16-19 face down), turned so the card ejects toward the right edge (x ≈ 88, y ≈ 45), because the bottom edge holds USB-C and the ESP. The ejected card sticks out ~4.2 mm (v0.2 note), so the holder sits at the right edge |
| U20 ESP32-C3-WROOM-02U | bottom right, module U.FL at the bottom edge (x ≈ 78-98, y ≈ 50-68); U10 + L4, U9, U21/U22 next to it on the nRF side |
| J6 USB-C + U34 + RP2040 block (U30, U31, Y30, U32) + U33 | bottom edge middle (x ≈ 55-75, y ≈ 55-68); U33 between U30 and U3's SWD/debug pins (bottom side of U3) |
| J4 TC2030-FP | near U3's bottom-left (SWD pins 3/4/9), clear of tall parts |
| Divider R1/R2/C9 | next to P0.20 (pin 2, U3 bottom-left corner), away from the bucks |
| LEDs D6, D30 | bottom edge near J6, visible through the lid/slot |
| Fiducials | 3, as v0.2 |
| Silk | "Driftwood Buoy 2" + "Nova Light 2 rev A 2026-12"; "CH1"-"CH8" row labels; "J5A CH1-4", "J5B CH5-8"; at J6: "USB-C: flashing only. No LTE TX on USB power"; "No CAN termination" |

Keep-outs: RF_KEEPOUT for J1 and J2 lines (In2 + B.Cu, GND vias only, `.kicad_dru` rule as v0.2);
U.FL pad voids on In1; B.Cu keep-out under each buck switch node (U1, U5, U7, U10); nothing under the
ESP module's U.FL connector; no copper/vias in the SIM no-pattern areas (v0.2 footprint).

---

## 12. Step list for the schematic and layout agents

Work only inside `light2/`. Never edit `light/`, `fw/`, `android/`. Run one heavy job at a time
(low memory). Keep renders small (≤ 1600 px PNG), delete temp files, disk is ~5 GB free.

### 12.1 Set-up

1. Create `light2/hw/{tools,lib,datasheets,reports,fab,autoroute}`.
2. Copy from `light/hw/`: `lib/ocean-live-device.kicad_sym` → `lib/nova-light-2.kicad_sym`;
   `lib/ocean-live-device.pretty/` → `lib/nova-light-2.pretty/` (drop `L_CommonMode_TDK_ACT45B`);
   `lib/3d/` only the models still used; `ocean-live-device.kicad_dru` → `nova-light-2.kicad_dru`;
   write new `fp-lib-table` / `sym-lib-table` with nickname `nova-light-2`.
3. Copy these tools to `light2/hw/tools/`: `gen_lib_extras.py`, `gen_schematic.py`, `gen_pcb.py`,
   `route_critical.py`, `autoroute.py`, `finish_route.py`, `route_fixups.py`, `check_pcb.py`,
   `check_footprints.py`, `render_copper.py`, `make_bom.py`, `price_bom.py`, `make_fab.py`,
   `impedance.py`, `netlist_read.py`, `attach_3d_models.py`. Do **not** copy `apply_pinmap.py`,
   `apply_sctl.py`, `apply_txguard.py`, `finish_route2.py`, `finish_route3.py` (one-off v0.2 edits;
   read them only as examples).
4. In every copied script: `PROJECT = "nova-light-2"`; replace Windows paths/venv comments with Linux
   ones; `kicad-cli` from PATH (KiCad 10.0.8); KiCad Python = system `python3` (`import pcbnew` works).
5. `kicad_sch_api` is not installed: `python3 -m venv <scratchpad>/venv && <venv>/bin/pip install
   kicad-sch-api==0.5.*` (v0.2 used 0.5.x; the generator notes its 90°/270° pin bug).
   Freerouting is not installed (Java is): download one Freerouting release jar (~20 MB) into the
   scratchpad only when the layout agent reaches autorouting; `autoroute.py` must call
   `java -jar <jar>` instead of `freerouting-cli.exe` and keep `-mp 1` per round.
6. Datasheets into `light2/hw/datasheets/` (small PDFs only, ≤ ~10 MB total): LMR38020, SY8089,
   TPS2116, SN74CBTLV3245A, SN74HC21, SN74LVC2G34, NUP2105L, ESP32-C3-WROOM-02U, W25Q16JV,
   RP2040 hardware-design guide (not the 600-page datasheet), TYPE-C-31-M-12 drawing. Copy the v0.2
   ones still used (CA-IF1051VS, MCP2518FD, P25Q64SH, SIT1051AT3).

### 12.2 `gen_lib_extras.py`

Keep: `LMR36506R5RPER` symbol, `NanoSIM_CD` symbol, `NanoSIM_BXCONN_SIM304-TZ7P` and
`TI_RPE_VQFN-HR-9` footprints. Drop: ACT45B. Add symbols (pinouts from the datasheets, each checked
and noted in the generator like v0.2 13.1): `LMR38020SDDAR` (SO-8 PowerPAD, KiCad footprint
`Package_SO:TI_SO-PowerPAD-8`), `SY8089AAAC` (SOT-23-5; expected 1 EN, 2 GND, 3 LX, 4 IN, 5 FB:
**verify**), `SN74CBTLV3245A` (TSSOP-20, pin 1 NC, 19 OE#, all switch pins passive). Everything else
uses KiCad 10 libraries: `MCU_RaspberryPi:RP2040`, `RF_Module:ESP32-C3-WROOM-02`, `Power_Management:TPS2116DRL`,
`Memory_Flash:W25Q16JVSS`, `74xx:74LS21`, `74xGxx:74LVC2G34`, `Power_Protection:USBLC6-2SC6`,
`Power_Protection:NUP2105L`, `Diode:BAT54C`, `Connector:USB_C_Receptacle_USB2.0_16P`,
`Connector:Conn_ARM_SWD_TagConnect_TC2030`, `Interface_CAN_LIN:MCP2517FD-xSL`, `Interface_CAN_LIN:TJA1051T-3`.

### 12.3 `gen_schematic.py`

1. Title block: "Driftwood Buoy 2 (Nova Light 2)", rev A, 2026-12-15; sheet A0 (or keep A1 and widen
   the coordinate grid); keep the "part table = netlist" style, every part with Value, Footprint, MPN,
   Manufacturer, LCSC, Notes; DNP attribute only on true DNP parts (C19/C20 match, C31, R22/C33 snubber,
   INT pull-ups if chosen DNP, D5).
2. Block A: J5A/J5B (`Conn_01x10_MountingPin`, SM10B footprint), both pin 1 → OBD12; F1 → 1812L110/48QR;
   rest of the input chain unchanged.
3. Block B: U1 path unchanged but output net `5V0_AO`; add U6 (TPS2116) → `5V_SYS`; FB1/U2 fed from
   `5V_SYS`. Add U5 LMR38020 (RT for 2.2 MHz, FB divider for 5.0 V, BOOT cap, VCC cap, PG unconnected or
   TP, EN from D3 + 100 k), L2; Q4/Q5 from `5V_AWAKE`; U7 SY8089 for `3V3_CAN` (replaces the v0.2 U7
   ME6211, keep the ref); U9 + U10 + D4 for Wi-Fi.
4. Block E (nRF9151): rewrite `nrf_pins` to Section 5.1. Add J2 GNSS chain and Q6/Q7 bias; LED D6 fitted;
   J4 footprint → `Tag-Connect_TC2030-IDC-FP_2x03_P1.27mm_Vertical`; remove U4 ADS1110, R13/R14, I2C.
   Divider VBAT_SENSE now to pin 2.
5. CAN: rewrite `can_channel(n, x0, y0, tx_capable)` → `can_channel(n, bus, x0, y0)` for n = 1..8,
   no TX link, no CMC, no test pads; TXCAN → TXD direct; Rn06/Rn07/Rn08 on all channels; net names
   `CANn_P`/`CANn_N` (H/L); bus nets `SPIA_*` / `SPIB_*`; INT to U11 (CH1-4 → gate A, CH5-8 → gate B).
   U15 flash on bus A with R26-R28, C35, C37 as v0.2. Per-bus 330 Ω (R23/R24 bus A, R25/R29 bus B).
6. Block G (Wi-Fi) and block H (USB/RP2040) per Sections 3, 5.2, 7, 8.
7. Run ERC (`kicad-cli sch erc --severity-all`) to 0/0, `check_footprints.py` to 0 problems, export the
   netlist, `make_bom.py`, `price_bom.py`. Netlist checks to script and report: no resistor across any
   CANn_P/CANn_N; every Un02 pin 8 has Rn07 to 3V3_CAN and Rn08 to Un01 pin 9 and nothing else; every
   Un02 pin 1 is on Un01 pin 1; no net joins VBUS to 5V0_AO, 5V_AWAKE or VBAT_P except through U6/U9;
   every RP2040 GPIO that reaches a target net goes through U33, a 2N7002 gate or D4.

### 12.4 `gen_pcb.py` and routing

1. `BW, BH = 100.0, 70.0`; `HOLES` = Section 11.1; replace `PLACE` with Section 11.2 coordinates; zones:
   In1 GND whole board; In2 islands 5V_SYS (U6 → FB1/U2 strip), VDD_SIP, 5V_AWAKE, 5V_CAN, 3V3_CAN,
   3V3_WIFI, 3V3_PROG, rest GND; RF keep-outs for J1 and J2; buck SW keep-outs for U1, U5, U7, U10;
   net classes per 11.1; stackup string unchanged.
2. `route_critical.py`: 12 V path from both connectors; U1 and U5 hot loops and SW nodes; the two SY8089
   loops; LTE and GNSS CPWG with via fences; USB pair; 8 CAN pairs connector → ESD → transceiver at
   0.20/0.45; SPI clocks of both buses; lock everything it lays.
3. `autoroute.py` (Freerouting, `-mp 1`, rounds) → `finish_route.py`; then hand-scripted fixes
   (`route_fixups.py` style) as needed. Keep each backup in `light2/hw/autoroute/`.
4. `check_pcb.py`: DRC with `--schematic-parity --severity-all --refill-zones` to 0 errors, 0
   unconnected, 0 parity; `render_copper.py` for small review PNGs; 3D renders small.
5. `make_fab.py`: remove the TX_LINKS guard (no links any more); add a guard that fails if any CANn
   termination-like resistor or any DNP part reaches the BOM/CPL; keep the ERC/DRC gate. Write the fab
   set to `light2/hw/fab/` only. **Do not order.**

### 12.5 Bench tests to plan (first boards)

Sleep current with and without USB cable (target ≤ 20 µA, programmer adds < 1 µA); scope all 8 S pins
through power-up, controller start/stop, power-down (must stay high until firmware releases one);
TPS2116 switchover with USB + 12 V hot-plug (no backfeed: VBUS with 12 V only, 5V0_AO with USB only);
ESP flashing through the RP2040 fork on a blank module; debugprobe flashing of a blank nRF9151;
CISPR 25 conducted pre-scan with U5 on/off; CA-IF1051VS silent mode receives (v0.2 open item);
GNSS fix with active and passive antennas.

---

## 13. Open items and risks

1. **MCP2518FD stock (592 at LCSC)**: enough for 74 boards. Plan Global Sourcing or consignment for more.
2. Sleep floor ~16-20 µA is at the 20 µA limit: TPS2116 Iq/PR1 divider and LMR38020 shutdown current
   are unverified. Measure; fallbacks in 4.2.
3. ESP-AT version/pins on the ESP32-C3 and Zephyr `esp_at` coexistence with nRF91 socket offload
   (firmware risk; fallback = direct AT client).
4. RP2040 fork ("Driftwood probe") with a second CDC and esptool reset mapping must be written; stock
   debugprobe covers the nRF only.
5. PTC derating in the absolute worst case (4.3).
6. Hardware-enforced isolation of the CAN SPI/CS lines (LVC buffers) vs v0.2 firmware rule: decide at
   schematic review (7).
7. GNSS active-antenna bias and COEX0 behaviour on the nRF9151 (10).
8. Enclosure for 100 × 70 mm and the three antenna exits (LTE, GNSS, Wi-Fi).
9. FCC/CE: LTE antenna within the nRF9151 grant; Wi-Fi antenna from Espressif's approved list;
   simultaneous transmission (LTE + Wi-Fi) may need a co-location assessment (**UNVERIFIED**).

---

## 14. Schematic rev A (2026-12-15): status and deviations from this plan

Files (all in `light2/hw/`): `nova-light-2.kicad_sch` (single A0 sheet, 326 parts, 9 DNP), `nova-light-2.kicad_pro`
(v0.2 settings + Light 2 net classes: Power, GND, CAN `CANn_P/N`, RF incl. `GPS_*`, new `USB` class 0.20/0.15),
`nova-light-2.net`, `sym-lib-table`, `fp-lib-table`, `nova-light-2.kicad_dru` (v0.2 copy), `lib/nova-light-2.*`
(+ `lib/3d` v0.2 models), `reports/` (ERC, footprint, netlist checks, `bom.csv`, `bom_jlc.csv`), `datasheets/`
(LMR38020, TPS2116, SN74CBTLV3245A). Tools: `tools/gen_lib_extras.py`, `tools/gen_schematic.py` (the part table is the
netlist; do not hand-edit the schematic), `tools/check_footprints.py`, `tools/check_netlist.py` (the 12.3 item 7
checks), `tools/netlist_read.py`, `tools/make_bom.py`. The layout tools of 12.1 step 3 are not copied yet.

Regenerate: `<venv>/bin/python hw/tools/gen_lib_extras.py && <venv>/bin/python hw/tools/gen_schematic.py`, then
`kicad-cli sch erc --severity-all`, `kicad-cli sch export netlist -o hw/nova-light-2.net hw/nova-light-2.kicad_sch`,
`python3 hw/tools/check_footprints.py`, `python3 hw/tools/check_netlist.py`, `python3 hw/tools/make_bom.py`.

Results: **ERC 0 errors, 0 warnings** (`--severity-all`); check_footprints **PASS** (only unused pad: U31 exposed pad,
left floating per Winbond); check_netlist **PASS** (127 checks: CAN pairs carry only connector + ESD + transceiver,
every S pin = Rn07 to 3V3_CAN + Rn08 from Un01 pin 9 only, TXCAN = TXD on all 8, VBUS reaches only U6/U9/U32/U34/
R61 and caps, every RP2040 signal crosses only through U33, Q30/Q31 gates or D4, ESP pins never wired directly to
the nRF or RP2040, all enables pulled down, no single-node nets). JLC BOM: 70 fitted LCSC lines, 293 placements.
PWR_FLAGs on GND, VBAT_P, 5V0_AO, VDD_SIP, 5V_CAN, 5V_AWAKE, 3V3_CAN, 3V3_WIFI, VBUS (rails fed through passive or
non-power-out pins).

Deviations (and why):

| # | Plan | Schematic | Why |
|---|---|---|---|
| 1 | U33 SN74CBTLV3245APWR (C7156, $0.29) | **SN74CB3T3245PWR** (C15298, $2.04, 3,110 stock, same TSSOP-20 pin table) | CBTLV is an NMOS-only switch: at VCC 3.3 V it passes only ~2.3-2.5 V. ESP32-C3 VIH = 0.75 × 3.3 = 2.48 V and nRF VIH = 2.31 V would fail, and a target-side pull-up on SWDCLK would fight the nRF pull-down (~140 µA). CB3T passes up to VCC, keeps Ioff. +$1.75/board. TI lists Ioff max 40 µA per pin (typ nA): measure the no-cable sleep current |
| 2 | GNSS bias via COEX0 (`AT%XCOEX0`), from 3V3, 33 Ω | **P0.23 = GNSS_ANT_EN** (app GPIO), Q6 SI2301 from **5V_SYS**, **100 Ω 1206** limit, 27 nH LQG15HS27NJ02D (C12669) | COEX0's supply pin (VIO?) and timing on the nRF9151 are unverified; an app GPIO always works (firmware raises it around GNSS sessions). 33 Ω from 3V3 would dissipate 0.33 W in a 0402 with a shorted antenna and droop VDD_GPIO; 100 Ω from 5 V limits a short to 50 mA / 0.25 W (1206) and still gives ~3.5 V at 15 mA. 27 nH: SRF ~1.7 GHz (47 nH resonates below L1). Pin budget now 31/32 used, P0.24 free on TP30 |
| 3 | Harness J5A / J5B | **J5** (CH1-4) and **J7** (CH5-8) | KiCad reads a trailing letter as a unit suffix ("J5A" = unit A of J5) and flags an annotation error. Silk can still read "CH1-4" / "CH5-8" |
| 4 | U5 RT for 2.2 MHz (11.5 k), FB for 5.0 V | **RT 12 k → ~2.1 MHz**, **FB 20 k / 5.1 k → 4.92 V** (all Basic) | 11.5 k and 24.9 k are Extended parts; 2.1 MHz is above the AM band and is the top of the LMR38020 SYNC range; 4.92 V is fine for the transceivers (4.5-5.5 V), SY8089s and U9 |
| 5 | L2 "pick at schematic"; L3/L4 SMNR4020-2.2UH (C135262) | L2 **FNR4030S4R7MT** (C167874, 4.7 µH, 2.3 A / Isat 3.2 A, 222k stock); L3/L4 **FNR4030S2R2MT** (C167869, 2.2 µH, 3.2 A / 5.8 A, 23k) | C135262 returned no stock figure; one 4 × 4 mm land pattern (`L_Changjiang_FNR4030S`, as L1) for all four inductors. L2 Isat 3.2 A is above every load case but below the LMR38020 3.8 A max HS current limit (short circuit only) |
| 6 | U5 EN from D3 + 100 k to GND | + **R46 100 k** in series to U5 EN; **R55 / R54 10 k** in series to U7 / U10 EN | EN must stay ≤ VIN + 0.3 V; on USB-only power WIFI_PWR_EN (or CAN_PWR_EN) may be high while VIN = 0. Series resistors limit the pin current |
| 7 | INT pull-ups (8 × 10 k, DNP-able) | none | MCP2518FD INT is push-pull from reset and U11 shares 3V3_CAN, so the AND inputs never float |
| 8 | FB2 as v0.2 (GZ2012D101TF, 0.8 A) | **BLM21PG121SN1D** (C79382, 3 A) | The 12 V input now carries up to 0.83 A absolute worst (4.3) |
| 9 | D6 / D30 green LED C72043 | **KT-0603G** (C12624, 432k stock) | C72043 showed 0 stock on 2026-12-15 |
| 10 | W25Q16JVUXIQ with `Memory_Flash:W25Q16JVSS` | project symbol `W25Q16JVUXIQ` (same pin numbers) | The KiCad symbol's footprint filter only allows SOIC: ERC warning |
| 11 | — | **R64 100 k** DBG_RXD (P0.01) pull-up to 3V3 | With no cable U33 is open and the nRF UART RX would float |
| 12 | WIFI_ON_SENSE "via 100 k" | **R60 10 k** from 3V3_WIFI to U33 B8; RP2040 GP18 internal pull-down | 100 k against the RP2040 ~50 k pull-down gives only 1.1 V (below VIH 2.0 V); 10 k gives ~2.75 V |
| 13 | 74xx / 74xGxx KiCad symbols | single-unit project symbols SN74HC21, SN74LVC2G34, SN74CB3T3245, LMR38020SDDAR, SY8089AAAC | the generator places one unit per part; pinouts cited in `gen_lib_extras.py` |

Still unverified (check before layout): **SY8089AAAC pinout** (1 EN, 2 GND, 3 LX, 4 IN, 5 FB; Silergy PDF not read in
this session) and whether it needs a feed-forward cap; ESP32-C3 strap/AT pins (3); the CB3T Ioff leakage in practice.

Sleep-floor update (4.2): the LMR38020 datasheet (SNVSC40E 7.5) gives **ISD = 3 µA typ, 10 µA max at VIN 24 V with
EN = 0 V**, more than the 1-3 µA assumed. Typical floor becomes ~17-21 µA, worst case well above 20 µA. Fallback if
measured over budget: a P-FET high-side switch on U5's VIN from VBAT_P, driven by AWAKE_EN (decide at layout
review whether to add the footprint now). TPS2116: Iq 1.32 µA typ (SLVSFG1A) confirmed.

Cost delta vs 10.1: +$1.75 (U33), +$0.02 (FB2), LED/inductor swaps ~0: **~$52 per board @100**.
