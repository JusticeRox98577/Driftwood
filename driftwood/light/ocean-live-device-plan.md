> **Owner decision (2026-11-16): build first, certify later. Hard cost cap: under US$100 per finished device** (board + parts + JLCPCB assembly + enclosure + SIM), ideally well under it at 10 units. Design for that cap.

> **Confirmed by the owner on their Ocean (2026-11-16): OBD pin 16 is powered constantly, including while the car sleeps.** The pin-16 question below is answered: the device can run always-on from pin 16 and measure the 12V battery directly; no energy store is needed to survive power loss (only, if at all, to ride through modem current peaks). Keep the sleep-current budget tight, because the device now draws from the 12V battery 24/7.

# Ocean Live Device: plan for a cellular OBD logger (US + EU)

Date: 2026-11-16. Status: plan only. Nothing is built or ordered yet.

How to read this:
- Every fact links to its source.
- **UNVERIFIED** means the research could not confirm it from an official source. Treat it as a guess until tested or checked.
- Money and time figures are **estimates** unless a price page is linked.

---

## 1. What the device does and doesn't do

### It does
- Plugs into the Ocean's OBD port and stays there.
- Wakes up **only when the car is already awake** (driving, charging, or awake for its own reasons).
- Listens to the bus first. If it must ask for data, it sends only the same UDS `0x22` reads the Ocean Live app already sends (BMS 7E1/7E9, BCM 7C1/7C9, gateway 7B6/7BE; see `app/src/main/java/com/justicemw/oceanlive/obd/Pids.kt` and `Elm.kt`).
- Stores readings, then uploads them over LTE-M to `api.oceanlive.org`.
- Goes fully quiet when the car goes quiet.

### It does not
- **Never wakes the car.** It sends nothing on CAN while the bus is silent. No TesterPresent. No timer polling.
- **Never keeps the car awake.** When traffic stops, it stops asking, flushes its data, and sleeps.
- No security-access bypass. No writes. No coding. Only reads the car already answers.
- No data while the car sleeps. If the car is asleep, there is nothing new to read.

### Honest limits
- Data only exists for the time the car is awake.
- Two things in the original brief may be wrong. Both must be measured on a real Ocean before the design is frozen:

| Brief says | Research says | Status |
|---|---|---|
| The Ocean needs CAN FD (that's why owners use a vLinker FD+) | The app's working code uses classic CAN, `ATSP6` (11-bit, 500 kbps). Vgate's page for the vLinker **FD** (not the FD+) markets it for [FORScan and Ford MS-CAN](https://www.vgatemall.com/products-detail/i-29/) and does not mention CAN FD at all. So "FD" may mean Ford, but the page never says so, and the FD+ was not checked. Press names the Ocean's 4 buses (CCAN, PTCAN, Inverter CAN, BCAN) as [all 500 kbps](https://electrek.co/2026/05/16/fisker-ocean-open-source-ev-story-after-bankruptcy/). The article does not say which bus reaches the OBD port, and it does not mention CAN FD. | **UNVERIFIED.** We still build with CAN FD parts. They cost little extra and are safe either way. |
| OBD power (pin 16) is off while the car sleeps | The app's "Watch 12V while the car sleeps" mode reads pin 16 with `ATRV` during sleep, which suggests pin 16 stays live. | **UNVERIFIED.** Measure it. If pin 16 stays live, the device must draw under 1 mA while parked. |

Why CAN FD parts anyway: a classic-only CAN controller answers any CAN FD frame with an **error frame**. That can disturb the bus, not just miss data ([Vector](https://elearning.vector.com/mod/page/view.php?id=365), [NXP community](https://community.nxp.com/t5/S32K/CAN-FD-Protocol-Exception-on-S32K396-not-working/m-p/2324438)). An FD-capable controller removes that risk.

---

## 2. Recommended architecture

### The pick

| Block | Pick | Why |
|---|---|---|
| Cellular + main MCU | **Nordic nRF9151 SiP** (`NRF9151-LACA-R7`) | One SKU for US + EU bands. Has GNSS and an app MCU built in, so no separate host chip. PSM floor 2.7 µA (at 3.7 V). Single 3.0–5.5 V supply. PTCRB, GCF, CE/RED, FCC. Operator certs for AT&T, Verizon, T-Mobile US, Deutsche Telekom, Vodafone, Telefónica. Norwegian vendor, so low FCC Covered List risk. [Key features](https://docs.nordicsemi.com/r/bundle/ps_nrf9151/page/nrf9151_html5_keyfeatures.html), [certs](https://nordicsemi.com/Products/Wireless/Low-power-cellular-IoT/nRF91-Series-certifications/nRF9151-Global-and-regulatory), [operator matrix](https://docs.nordicsemi.com/r/bundle/comp_matrix_nrf9151/page/comp/nrf9151/nrf9151_operator_certifications.html) |
| CAN FD controller | **Microchip MCP2518FD** (SPI) | Has a true **Listen Only** mode. Low Power Mode 4 µA typ / 10 µA max (Sleep mode is 15 µA typ). Set `SERR2LOM=1` so a system error drops it to Listen Only. The default (`0`) drops it to Restricted Operation instead. Never use Restricted Operation, because it still ACKs. That ACK behaviour comes from ISO 11898-1 and is not spelled out in this datasheet (**UNVERIFIED** here). [Datasheet DS20006027B](https://cdn.sparkfun.com/assets/8/a/c/b/5/MCP2518FD_datasheet.pdf) |
| CAN transceiver | **TI TCAN1462V-Q1** | CAN FD to 8 Mbps. In standby the VCC current is 0.2 µA typ / 2 µA max, but the VIO current is 8.5 µA typ / 15 µA max, so plan on **~9 µA typ, ~17 µA max**. VCC can be switched off in standby. Wakes the MCU when the *car's* traffic starts. ±58 V bus protection. [Product](https://www.ti.com/product/TCAN1462-Q1), [datasheet](https://www.ti.com/lit/ds/symlink/tcan1462-q1.pdf). Second source: [NXP TJA1462A](https://www.nxp.com/products/TJA1462) |
| Hardware TX guard | Series 0 Ω link between the controller's TXCAN and the transceiver's TXD, **not fitted** in the passive build, plus a pull-up on TXD | A pull-up alone is not a guard, because the controller's push-pull TXCAN output overrides it. A GPIO-controlled gate is not a guard either, because firmware controls it. Only the unfitted link makes the passive build physically unable to drive the bus. The MCP251863 combo chip may connect TXCAN to TXD internally, which would make this guard impossible (**UNVERIFIED**; check its pinout). |
| Input protection | Fuse/PTC → P-FET reverse protection (0 µA) → SMCJ TVS, standoff above 24 V | Designed to survive jump start (24 V) and reverse battery (-14 V for 60 s), which are ISO 16750-2 tests, plus ISO 7637-2 transient pulses. The exact levels come from the standards, which were not checked (**UNVERIFIED**). Copy TI ref designs [TIDUC41](https://ti.com/lit/ug/tiduc41/tiduc41.pdf) / [TIDUB49](https://ti.com/lit/pdf/tidub49). Alternative to P-FET: [LM74700-Q1](https://www.ti.com/product/LM74700-Q1) (80 µA when on, ~1 µA off). |
| Main regulator | **TI LM5164-Q1** buck | 6–100 V input, so it survives an unsuppressed load dump (up to ~101 V). 10.5 µA no-load Iq. 1 A out. [Product](https://www.ti.com/product/LM5164-Q1) |
| Energy store | **Supercap (EDLC), not lithium** | Enough for a last upload after OBD power drops (~6 J needed, design for ~15 J). Avoids UN38.3 shipping rules, IATA lithium rules and EU Battery Regulation Art. 11 (removable battery from 18 Feb 2027). EDLCs are dangerous goods UN3499, but cells of ≤0.3 Wh (1,080 J) are exempt under special provision 361 (**UNVERIFIED**; confirm with the carrier). Energy is E = ½CV². One 10 F cell holds 45 J at 3.0 V, but only 31 J at the 2.5 V derating used for the +85 °C rating. That is **~26 J usable** if the converter runs down to 1.0 V. The earlier figure of "~34 J usable at 2.5 V" was wrong. 26 J still meets the ~15 J design target. Options: [Kyocera AVX SCC](https://kyocera-avx.com/products/supercapacitors/scc-series-automotive-grade/), [Eaton TVA](https://www.digikey.gr/en/product-highlight/e/eaton/automotive-grade-3-0-v-supercapacitors-tva-series), [KEMET 5.5 V modules](https://www.mouser.ca/kemet-aec-q200-supercapacitors). |
| Hold-up converter | Small buck-boost (TI TPS63xxx class) | **UNVERIFIED** part; datasheet not checked. Feeds the nRF9151 supply rail from the supercap. The nRF9151 takes a single 3.0–5.5 V supply, so 3.8 V is a choice, not a requirement; 3.3–3.8 V works. Its minimum input voltage sets the usable supercap energy. |
| Modem bulk cap | Low-ESR bulk cap on modem rail | LTE-M bursts ~0.5 A (**UNVERIFIED** estimate; measure). |
| Antenna | External or on-board LTE + GNSS antenna **within the nRF9151 grant's antenna type and gain** | Staying inside the module grant keeps the FCC modular approval valid ([FCC module guidance](https://fcc.gov/sites/default/files/33-Modules-Integration-Instructions-TCB_Oct_2023.pdf)). A different antenna can mean a permissive change or your own FCC ID. The grant (FCC ID 2ANPO00NRF9151, Parts 22/24/25/27/90) normally assumes **≥20 cm from the body**. An OBD dongle in the driver's footwell may sit closer to the knee, which could need an RF exposure evaluation (**UNVERIFIED**; ask the lab). |
| SIM | **1NCE IoT Lifetime Flat** | $14 once for 10 years, 500 MB + 250 SMS, plus a SIM format fee of $1–2.50. Top-up is $10 per 500 MB ([US pricing](https://1nce.com/en-us/1nce-connect/pricing), checked 2026-11-16). The EU price (~EUR 12) is **UNVERIFIED**. That is ~4 MB/month, so batch uploads and keep payloads tiny. |

### Bands and carriers to know
- nRF9151 LTE-M bands: 1,2,3,4,5,8,12,13,18,19,20,25,26,28,66,85,106. **No B71, no B14.**
- T-Mobile US may use B71 in rural areas. Whether B71 is required is **UNVERIFIED** ([forum post](https://devzone.nordicsemi.com/f/nordic-q-a/113881/t-mobile-certification-requirements-for-lte-m-cat-m)). The nRF9151 already has a T-Mobile cert, which suggests it is not required.
- Plan US coverage on **AT&T + T-Mobile**. Verizon needs its own device certification and is usually not reachable on roaming IoT SIMs.
- Don't count on 2G fallback. EU 2G is closing (Telekom DE 30 Jun 2028 ([press](https://www.telekom.com/en/newsroom/latest-updates/media-information/2024/10/2g-switch-off-ensures-better-network)), KPN NL 1 Dec 2027, moved back from end 2025 ([KPN](https://www.overons.kpn/nieuws/en/from-2g-to-5g-how-new-mobile-technology-is-replacing-older-generations/))).
- On a roaming SIM the visited network must grant PSM/eDRX. Ask 1NCE for a per-network PSM/eDRX list. 1NCE does not name its US LTE-M carriers (**UNVERIFIED**).

### One alternative

| Block | Alternative | Trade-off |
|---|---|---|
| MCU | **ESP32-C5** (2× TWAI with CAN FD and a listen-only mode that sends no ACKs or error frames; Wi-Fi 6, BLE) ([ESP-IDF TWAI](https://docs.espressif.com/projects/esp-idf/en/latest/esp32c5/api-reference/peripherals/twai.html)) | Native CAN FD, no MCP2518FD. Adds Wi-Fi/BLE (could pair with phone). But it still needs a separate modem, so more parts and more power. |
| Modem | **Quectel BG95-M3** (`BG95M3LA-64-SGNS`) ([Quectel intro](https://developer.quectel.com/en/wp-content/uploads/sites/2/2024/11/Quectel_BG95BG77BG600L_Series_LPWA_Module_Introduction_V2.9.pdf)) | Widest carrier list, has B71 on NB-IoT. But it costs more (CAD 34.64 @100, [DigiKey CA](https://www.digikey.ca/en/products/detail/quectel/BG95M3LA-64-SGNS/13278150)), needs a host MCU, and Quectel is on the US DoD Section 1260H list, which [Quectel is contesting](https://www.quectel.com/news-and-pr/challenging-wrongful-section-1260h-designation/). Secondary sources up to Oct 2026 show cellular modules under consideration for the FCC Covered List but not added. Check [fcc.gov/supplychain/coveredlist](https://www.fcc.gov/supplychain/coveredlist) before you rely on this (**UNVERIFIED**). Other low-risk modems: Sequans GM02S, Semtech HL7900 (vendor claims). |

**Avoid:** u-blox SARA-R5/R52 and LEXI-R4. u-blox [left the cellular business](https://rcrwireless.com/20250115/internet-of-things-4/u-blox-quits-cellular-iot); roadmap and supply are unclear. Avoid nRF9160 (maintenance only) and nRF9161 (Nordic says use nRF9151 for new designs).

---

## 3. Stage 1: prototype from dev boards

### Shopping list

| Item | Price | Link | Notes |
|---|---|---|---|
| Nordic nRF9151-DK | $102.43 (DigiKey US, qty 1, 286 in stock, checked 2026-11-16). EU price **UNVERIFIED** | [DigiKey](https://www.digikey.com/en/products/detail/nordic-semiconductor-asa/NRF9151-DK/24420446) | Main board. Modem + MCU + GNSS. |
| MCP2518FD breakout + CAN FD transceiver (TCAN1462 or TJA1462) | Not researched | MCP251863 combines both ([Mouser](https://www.mouser.in/new/microchip/microchip-mcp251863-controllers/)) | Any breakout with a Listen Only capable controller and an exposed TXD you can pull up. |
| OBD-II 16-pin male plug | Not researched; 12-week lead at DigiKey | [SparkFun 09911](https://www.digikey.com/en/products/detail/sparkfun-electronics/09911/17828258) | To build your own pigtail. |
| 1NCE IoT SIM | $14 + $1–2.50 SIM format fee | [1NCE](https://1nce.com/en-us/1nce-connect/pricing) | Test data path. |
| Current meter that reads µA and mA | Not researched | — | For sleep-current and pin-16 tests. |
| Optional: Waveshare BG95-M3 Zero | $54.99 | [Waveshare](https://waveshare.com/bg95-m3-zero.htm) | Only if you want to compare the alternative modem. |
| Optional: Thingy:91 X | ~$99 | [DigiKey UK](https://www.digikey.co.uk/en/products/detail/nordic-semiconductor-asa/THINGY91X/25650019) | Ready-made nRF91 unit for cellular power tests. |

Dev-board total: roughly **$155–$300** (estimate; CAN breakout and meter not priced).

### Test order on the car
Do these in this order. Do not skip ahead. No step sends a CAN frame until step 5.

1. **Measure pin 16 while the car sleeps.** Lock the car, wait over 30 minutes, measure pin 16 to pin 4. Is it live? This decides the sleep-power design.
2. **Measure your own vLinker's draw** asleep and awake, as a baseline. Vgate states 51 mA running and 3 mA sleep for the [vLinker FD](https://www.vgatemall.com/products-detail/i-29/). The FD+ figures are **UNVERIFIED**.
3. **Listen-only capture with the car awake.** Physically cut or remove the wire from the controller's TX to the transceiver's TXD, pull TXD high, and put the controller in Listen Only. Record: bit rate, any FD frames, any broadcast traffic at all.
   - If you see broadcast frames: a mostly passive logger is possible.
   - If the port is silent until you ask: the gateway only passes UDS. The device must send requests (only while awake, step 5).
4. **Watch the car fall asleep with the logger plugged in (still listen-only).** Confirm the bus goes quiet on the normal schedule. Confirm the device sleeps too, and does not change the car's sleep timing.
5. **Only now: one UDS read.** With the car clearly awake (driving or charging), send one `0x22` read the app already uses. Check the reply. Then stop.
6. **Rate-limited reads during a drive and a charge.** Same IDs as the app. Strict request/response. Stop on the first error or when traffic stops.
7. **Repeat step 4 with reads enabled.** The car must still sleep on time. If it doesn't, fix this before anything else.
8. **Cellular upload test.** Upload a batch to a test endpoint. Measure energy per upload (estimated ~0.3 W for 20 s, **UNVERIFIED**).
9. **Power-loss test.** Pull power mid-upload. Confirm the last-gasp flush works from the hold-up store and there is no reconnect loop.

A note from r/Fisker: a commenter reported a fried gateway from OBD mileage trackers (**UNVERIFIED** anecdote). Treat it as a reason to stay passive by default and rate-limit hard.

---

## 4. Stage 2: custom board

### Block diagram (text)

```
OBD pin 16 (12 V) ──> Fuse/PTC ──> P-FET reverse protect ──> TVS (SMCJ, >24 V standoff)
                                                              │
                                                              v
                                                    LM5164-Q1 buck (5 V or 4 V)
                                                              │
                                     ┌────────────────────────┤
                                     v                        v
                         Current-limited charge         Pin-16 voltage sense ──> nRF9151 ADC
                                     │
                                     v
                          Supercap (2.5 V cells or 5.5 V module)
                                     │
                                     v
                          Buck-boost ──> 3.8 V modem rail (+ low-ESR bulk cap)
                                     └─> 3.3 V logic rail
                                                │
         ┌──────────────────────────────────────┼─────────────────────┐
         v                                      v                     v
   nRF9151 SiP  <──SPI──>  MCP2518FD  <──>  TCAN1462V-Q1  <──>  OBD pins 6 (CAN-H) / 14 (CAN-L)
   (LTE-M, GNSS, app MCU)                     TXD pull-up + jumper (hardware TX guard)
         │
         ├──> LTE antenna (within module grant)
         ├──> GNSS antenna
         └──> SIM (1NCE)

OBD pin 4 / 5 ──> ground
```

### BOM

Prices only where research found them. Everything else is "not researched".

| Part | Part number | Qty | Unit @10 | Unit @100 | Source |
|---|---|---|---|---|---|
| Cellular SiP | NRF9151-LACA-R7 | 1 | $22.60 (cut tape) | $19.88 (T&R; DigiKey, 2,648 in stock, checked 2026-11-16). $15.93 elsewhere is **UNVERIFIED** | [DigiKey](https://www.digikey.com/en/products/detail/nordic-semiconductor-asa/NRF9151-LACA-R7/24713453) |
| CAN FD controller | MCP2518FD (or MCP251863 combo) | 1 | not researched | not researched | |
| CAN FD transceiver | TCAN1462V-Q1 (or TJA1462A) | 1 | not researched | not researched | |
| Buck | LM5164-Q1 | 1 | not researched | not researched | |
| Reverse protection | P-FET (or LM74700-Q1) | 1 | not researched | not researched | |
| TVS | SMCJ class, >24 V standoff | 1 | not researched | not researched | |
| Supercap | AEC-Q200 EDLC, 10 F 3.0 V (or 2× 25 F) | 1–2 | not researched | not researched | |
| Buck-boost | TPS63xxx class (**UNVERIFIED**) | 1 | not researched | not researched | |
| Antennas | LTE + GNSS, per module grant | 2 | not researched | not researched | |
| OBD plug / shell | J1962 male shell kit | 1 | not researched | not researched | [Alibaba](https://www.alibaba.com/product-introduction/Only-Housing-No-PCB-OBD-Plug_1601040972829.html) |
| SIM | 1NCE Lifetime Flat | 1 | $14 + $1–2.50 | $14 + $1–2.50 | [1NCE](https://1nce.com/en-us/1nce-connect/pricing) |
| Passives, connectors, PCB | — | — | — | — | |
| **Board total (estimate, excl. SIM and enclosure)** | | | **~$35–60** | **~$25–50** | Research estimate, **UNVERIFIED** |

### Assembly (JLCPCB, official fee page)
From [JLCPCB assembly pricing](https://jlcpcb.com/help/article/pcb-assembly-price):
- Setup: $8.18 (Economic) or $25.56 / $51.12 (Standard, 1 / 2 sides).
- Stencil: $1.53 (Economic) or $8.21 / $16.42 (Standard).
- SMT: $0.0016 per joint. Extended-part loading: $3.07 per part type.
- **X-ray for the LGA modem (per component): $1.64 each (1–10 pcs), $0.82 each (11–50 pcs), $0.49 each (51–200 pcs).** Pay for this. LGA pads hide bad joints.
- Test fixture (Standard): $24.63 (30–99 pcs), $41.04 (100–199 pcs).
- Worked example, ~300 joints, 15 extended parts, 100 boards: ~$150–$250 per batch in fees (estimate).

### Enclosure
- **10–100 units:** 3D-printed or MJF housing (JLC3DP) around a J1962 PCB-mount plug. Heat and UV resistance in a parked car are **UNVERIFIED**. Test one in summer sun.
- **100–500+ units:** off-the-shelf J1962 shell kit with custom logo. MOQ ~100–500 pcs (Alibaba listings).
- Keep the antenna area free of metal and away from the plug pins.

### Labels the product needs
- US: "Contains FCC ID: 2ANPO00NRF9151". The FCC ID is confirmed: grant documents are filed under it ([fcc.report](https://fcc.report/FCC-ID/2ANPO00NRF9151/7224934.pdf)), and Nordic's own integration text gives this label. The module is licensed (Parts 22/24/27), so the host-label rule comes from [47 CFR 2.925](https://www.law.cornell.edu/cfr/text/47/2.925) and KDB 784748, not from [15.212](https://www.law.cornell.edu/cfr/text/47/15.212), which covers Part 15 modules.
- EU: CE mark, type/batch/serial, maker name and postal address, EU economic operator's details, WEEE bin symbol.

---

## 5. Firmware outline

### States

| State | What it does | Exits when |
|---|---|---|
| **OFF / ASLEEP** | MCU deep sleep. Transceiver in standby (~9 µA typ, VIO only). Modem off or PSM. Sends nothing. | Transceiver sees the car's own bus traffic (wake pattern), or pin-16 voltage rises above ~13 V (charging/driving). |
| **CAR AWAKE: LISTEN** | Controller in Listen Only. Log any broadcast frames. Confirm the car is awake for its own reasons. | Traffic is steady and the car is clearly awake (driving/charging) → READ. Traffic stops → FINISH. |
| **READ (UDS)** | Send only the `0x22` reads the app already uses, same ECU IDs as `Pids.kt`. Strict request/response. Rate-limited. No TesterPresent. No timer polling when idle. Auto-retransmit off, auto bus-off recovery off. | Any error-passive or bus-off → stop all TX, back to LISTEN. Traffic stops → FINISH. |
| **UPLOAD** | Batch, compress, send to `api.oceanlive.org` over LTE-M. Backoff on failure. | Done, or max retries reached (keep data for next wake). |
| **FINISH AND SLEEP** | Flush buffer (from supercap if OBD power is gone). Modem to PSM or power cut. Transceiver to standby. | → OFF / ASLEEP. No reconnect loop. |

### Safety rules in code
- First boot and default mode: **passive (listen-only)**. Reads must be enabled per device.
- Never transmit on a silent bus. Ever.
- Stop the moment traffic stops.
- In the passive hardware build the TX link is left unfitted, so firmware can't override the guard.

### OTA updates
The full design is in `ota-design.md` (2026-11-18); the device-server contract is in `protocol-v1.md` 3.7 and 4.4. In short:
- Signed images only (MCUboot, the owner's ECDSA P-256 key). The device refuses unsigned, wrongly signed and older firmware.
- Both image slots are in the nRF9151's internal flash. A rollback slot is kept: a new image that does not confirm itself after a verified check-in goes back to the previous one.
- Download only while the car is awake (the car's DC-DC carries it), inside normal check-ins. Install only when the car is parked with a healthy battery. Never in self-protect. No supercap is fitted (design 1, DNP footprint only), and MCUboot's swap survives power loss.
- Modem firmware: Nordic delta updates. Full modem updates are out (they need 4 MB of always-reachable external flash).
- Data: about 333 kB per typical update, at most 4,000 kB a year per device.
- Publish a minimum security-update period (needed for UK PSTI and EU CRA).

### Security (needed for EN 18031 / RED cyber, PSTI, CRA)
- Unique per-device credentials. **No default passwords.**
- TLS to the server.
- Device identity key provisioned at factory.
- Keep an SBOM. Publish a vulnerability-reporting page (e.g. on oceanlive.org).
- Keep the data budget: 500 MB over 10 years ≈ 4 MB/month on 1NCE.

---

## 6. Server and app integration

Note: the endpoint shapes below are a **proposal**. The research did not look at the current server code.

### Endpoint (proposed)
- `POST /device/v1/ingest` on `api.oceanlive.org` (Cloudflare Worker). Body: compact batch (timestamp, ECU, DID, value). Auth: the device's own credential, not a user token.
- `GET /device/v1/firmware/<rid>` for signed OTA images, offered in the check-in reply (`protocol-v1.md` 3.7, 4.4).

### Pairing to an account
- Each device has a unique ID and a claim code (QR on the label).
- User signs in to Ocean Live (accounts are already required), scans the QR, and the server binds the device to that account and VIN.
- Unpairing in the app wipes the binding and the device's stored data.

### MQTT / Home Assistant
- Not covered by research. Suggested approach: the device talks only to the Ocean Live server. The server offers an opt-in MQTT or Home Assistant bridge per user. This keeps the device simple and the data budget small.

### Privacy (US and EU)
- **Location off by default.** Opt-in at pairing. Easy to turn off and wipe. The EDPB says not to collect location continuously by default and to let users turn it off at any time ([EDPB connected vehicles, at a glance, June 2026](https://www.edpb.europa.eu/system/files/2026-11/edpb-guidelines-at-a-glance-connected-vehicles-mobility-data_en.pdf)).
- **Do not upload speed together with location by default.** The EDPB treats "offence-revealing" data (e.g. speed combined with location) as data whose external processing is generally forbidden. Process it on the device or phone instead.
- Consent at pairing (ePrivacy Art. 5(3) + GDPR legal basis). The EDPB says reading data stored in a car needs prior consent under Art. 5(3).
- Never sell or share data. In a proposed settlement filed 8 May 2026, GM/OnStar agreed to pay $12.75M in California over sales of driving data. The settlement still needs court approval ([Loeb](https://www.loeb.com/en/insights/publications/2026/05/unpacking-californias-record-ccpa-settlement-with-gm-over-connected-vehicle-data-sales)).
- Stated retention period. Encryption in transit and at rest. Delete-my-data in the app. Breach plan.
- **Data export** (CSV/JSON) in the app. Likely covers the EU Data Act "access by design" rule for products placed on the market after 12 Sep 2026 ([Matheson](https://www.matheson.com/insights/the-data-act-access-by-design-requirement-comes-into-force/)). Scope is **UNVERIFIED**; get legal review.
- EU transfers to US servers need Data Privacy Framework or SCCs.
- Appoint a GDPR Art. 27 EU representative ([Art. 27](https://gdpr-info.eu/art-27-gdpr/)) and a UK one.
- Do a DPIA early.

---

## 7. Selling in the US and EU

### Checklist

| # | Item | Market | Required? | Est. cost | Est. time | Source |
|---|---|---|---|---|---|---|
| 1 | FCC Part 15B (digital part) | US | Likely **exempt** (15.103(a), device used only in a vehicle). Exemption is **UNVERIFIED** for OBD dongles; get a lab opinion. Voluntary pre-scan recommended. | Pre-scan: not researched | — | [47 CFR 15.103](https://www.law.cornell.edu/cfr/text/47/15.103) |
| 2 | FCC radio (Parts 22/24/27) | US | Covered by nRF9151 modular grant if you follow its antenna/RF rules. Add "Contains FCC ID" label. | $0 extra | — | [15.212](https://www.law.cornell.edu/cfr/text/47/15.212) |
| 3 | SDoC compliance statement | US | Only if 15B exemption doesn't apply. US-based responsible party. | Small | — | [2.1077](https://www.law.cornell.edu/cfr/text/47/2.1077) |
| 4 | FCC Covered List check | US | Avoid Covered List suppliers in module and logic parts. Nordic is low risk. | $0 | — | [FCC 25-71](https://docs.fcc.gov/public/attachments/FCC-25-71A1.pdf), [Cooley 2026](https://www.cooley.com/news/insight/2026/2026-07-29-fcc-expands-restrictions-on-covered-list-equipment-and-supply-chains) |
| 5 | PTCRB / IoT Network Certified | US | Yes. End device needs its own cert even with a certified module. | INC certification fee $1,500 (variant $1,000), plus lab tests that each lab prices. Total ~$5k–$20k (**UNVERIFIED**) | 4–10 weeks | [INC](https://iotnetworkcertified.com/get-certified/), [AT&T FAQ](https://iotdevices.att.com/faq.aspx) |
| 6 | AT&T acceptance | US | Yes if on AT&T. No AT&T charge with approved module. | ~$0 | — | [AT&T IoT](https://iotdevices.att.com/) |
| 7 | T-Mobile Network Ready | US | Yes if on T-Mobile. No charge with certified module. | ~$0 | ~5 business days | [T-Mobile](https://www.t-mobile.com/business/solutions/iot/device-certification/process) |
| 8 | Verizon ODI | US | Only if you want Verizon. Needs insurance certificate. Skip at first. | Not published | — | [Verizon OD](https://opendevelopment.verizonwireless.com/get-certified) |
| 9 | BIS connected-vehicle rule check | US | Use non-PRC/Russia module, firmware, cloud. Whether a dongle is in scope is **UNVERIFIED**. | $0 | — | [15 CFR 791](https://www.govinfo.gov/content/pkg/FR-2025-01-16/html/2025-00592.htm) |
| 10 | Product liability insurance | US + EU | Not legally required; Verizon, retailers, Amazon want it. | ~$500–$3,000/yr (**UNVERIFIED**) | — | — |
| 11 | CE under RED 2014/53/EU | EU | Yes. DoC + technical file (keep 10 yrs). Module cuts radio testing. | ~€5k–15k (**UNVERIFIED**; DEKRA "from €13,800") | 3–6 weeks | [DEKRA via Telekom](https://hardware.iot.telekom.com/Document/7581064112225629843/DEKRA%20IoT%20-%20CE%20Mark%20Modular%20-%20Product%20Information.pdf) |
| 12 | RED cybersecurity (EN 18031-1/-2) | EU + NI (GB if sold CE-marked) | Yes, since 1 Aug 2025 (Delegated Reg. (EU) 2022/30). It applies in Northern Ireland by law. GB has not adopted it, but CE-marked radio equipment sold in GB must meet it. Self-assessment is possible if there are no default passwords and OTA is secure. Otherwise a notified body is needed, and the exact OJ restrictions on the standard are **UNVERIFIED**. | €3k–10k docs; +€5k–15k if notified body (**UNVERIFIED**) | +4–8 weeks if NB | [Spanish ministry guide](https://digital.gob.es/content/dam/portal-mtdfp/avance-digital/telecomunicacion-e-infraestructuras-digitales/areas_interes/equipos-telecomunicacion/documents/Guia-aplicacion-EN-18031.pdf), [gov.uk factsheet](https://www.gov.uk/government/publications/radio-equipment-regulations-2017/regulation-eu-202230-factsheet) |
| 13 | **UN ECE R10 E-mark** | EU + UK | **Very likely yes.** Aftermarket parts "related to vehicle data bus" need it. Biggest EU item. | €8k–20k (**UNVERIFIED**) | 4–10 weeks | [VCA045](https://www.vehicle-certification-agency.gov.uk/download-publication/4513/Type-Approval-for-Electro-Magnetic-Compatibility%20(1)/), [Applus+](https://www.appluslaboratories.com/global/en/what-we-do/service-sheet/unece-regulation-r10) |
| 14 | RoHS + REACH | EU | Yes. Supplier declarations in tech file. | Small | — | — |
| 15 | EU economic operator (MSR Art. 4) + GPSR duties | EU | Yes. A US seller needs an EU authorised rep or importer under MSR Art. 4, because the product falls under RED. GPSR (EU) 2023/988 has applied since 13 Dec 2024 and still covers what RED does not. That includes product and contact information on online listings (Art. 19), accident notification through the Safety Business Gateway (Art. 20) and traceability. How exactly GPSR and RED split is **UNVERIFIED**; check with the EU rep. | €300–1,500/yr (**UNVERIFIED**) | — | [MSR 2019/1020 Art. 4](https://eur-lex.europa.eu/eli/reg/2019/1020/oj/eng), [GPSR 2023/988](https://eur-lex.europa.eu/eli/reg/2023/988/oj/eng) |
| 16 | WEEE registration (per country) | EU | Yes. Germany needs a German authorised rep. | ear fees, net of VAT: €9.50/type, €32.80/quarter, €50.60 AR confirm (confirmed). Rep €300–1,000/yr (**UNVERIFIED**) | — | [stiftung ear](https://www.stiftung-ear.de/en/guides/costs-and-fees/) |
| 16b | Packaging EPR (e.g. Germany VerpackG / LUCID registration; EU PPWR 2025/40) | EU | Yes, for packaging shipped to consumers. Register before you sell in Germany. Fees and other countries' rules are **UNVERIFIED**. | Small (**UNVERIFIED**) | — | — |
| 17 | EU Battery Regulation | EU | **Not needed with a supercap.** (That EDLCs are outside the definition is **UNVERIFIED**.) | €0 | — | [TÜV SÜD](https://www.tuvsud.com/en-gb/resource-centre/blogs/uk/testing-and-certification-blog/eu-battery-regulation-2027-article-11) |
| 18 | Cyber Resilience Act | EU | Reporting from 11 Sep 2026; full from 11 Dec 2027 (SBOM, vuln handling, support period). | Process cost | — | [EC CRA](https://digital-strategy.ec.europa.eu/en/factpages/cyber-resilience-act-implementation) |
| 19 | GDPR Art. 27 rep + DPIA | EU (+ UK rep) | Yes for continuous telematics. | €500–2,000/yr (**UNVERIFIED**) | — | [Art. 27](https://gdpr-info.eu/art-27-gdpr/) |
| 20 | UK: CE accepted, PSTI, UK importer, UK WEEE | GB | CE OK in GB. Comply with PSTI (no default passwords, vuln contact, update period). Vehicle exclusion for OBD dongles is **UNVERIFIED**. | Small | — | [gov.uk PSTI](https://www.gov.uk/guidance/regulations-consumer-connectable-product-security) |

### What the pre-certified module saves
- No FCC certification of your own for the radio (use the module grant).
- Much smaller PTCRB test set (mostly network items).
- No AT&T or T-Mobile fee.
- Reduced CE radio testing.

### What still has to be tested on your product
- PTCRB end-device network tests (and AT&T antenna TRP/TIS limits).
- CE: EMC, electrical safety (EN 62368-1), RF exposure, reduced radio set (typical standards, **UNVERIFIED** against the current OJ list).
- EN 18031 cyber assessment.
- R10 E-mark: CISPR 25 emissions, ISO 11452 immunity, transients.
- Optional voluntary FCC 15B pre-scan.

---

## 8. Money (all estimates)

### Unit cost

| Item | @10 units | @100 units |
|---|---|---|
| Board parts (incl. nRF9151) | $35–60 | $25–50 |
| Assembly, stencil, setup, X-ray (spread per unit) | $10–25 | $2–3 |
| Enclosure (3D print / shell) | $5–15 | $3–8 |
| SIM (1NCE, 10 years) | $15–17 | $15–17 |
| Packaging, label, shipping in | $3–5 | $2–4 |
| **Unit cost** | **~$70–120** | **~$50–80** |

### Certification budget (one-off)

| Route | Estimate |
|---|---|
| US only (PTCRB/INC + lab, optional 15B scan) | ~$5k–20k |
| EU + UK (CE RED, EN 18031, R10 E-mark, reps, WEEE) | ~€16k–60k one-off + ~€1.5k–5k/yr |
| **US + EU total** | **~$23k–92k one-off + ~$2k–9k/yr (incl. insurance)** |

How these add up (corrected; the earlier €25k–60k and $35k–85k did not match the checklist):
- One-off EU items from Section 7: CE €5–15k, EN 18031 €3–10k (+€0–15k if a notified body is needed), R10 €8–20k. That totals €16k–60k.
- Yearly EU items: EU rep €0.3–1.5k, WEEE rep €0.3–1k, ear fees ~€0.2k, GDPR rep €0.5–2k. That totals ~€1.3k–4.7k, and UK reps are not priced.
- The conversions use €1 ≈ $1.10–1.20 (**UNVERIFIED** rate). All inputs are **UNVERIFIED** ranges.

### Data plan
- 1NCE: $14 / EUR 12 once per device for 10 years (500 MB). Top-up $10 per 500 MB.
- Bundle it in the price. No subscription needed if uploads stay small.

## 9. Risks and open questions

### Only a real Ocean can answer
1. Does pin 16 stay live while the car sleeps? (Decides sleep budget.)
2. Is there any CAN FD traffic on OBD pins 6/14, or only classic 500 kbps?
3. Does the OBD port show broadcast traffic, or does the gateway only pass UDS replies?
4. Which internal bus feeds the OBD port?
5. Does a listen-only device change the car's sleep timing at all? (It should not.)
6. Do the app's UDS reads, sent only while driving/charging, delay sleep?
7. What read rate is safe for the gateway? (Reddit anecdote about a fried gateway, **UNVERIFIED**.)
8. Real energy per LTE-M upload, and PSM/eDRX granted on the 1NCE SIM in your area.
9. Footwell temperature in a parked car in summer (supercap and enclosure life).

### Business and regulatory risks
- R10 E-mark cost and whether it's truly required for this device (confirm with a Technical Service).
- FCC 15.103 exemption for an OBD dongle (get a lab opinion).
- EN 18031 self-assessment vs notified body.
- T-Mobile B71 requirement and rural coverage.
- nRF9151 16-week factory lead time. DigiKey had 2,648 SiPs and 286 DKs in stock on 2026-11-16.
- RF exposure: the module grant assumes ≥20 cm from the body, and a footwell dongle may sit closer (**UNVERIFIED**).
- Fisker no longer exists; a future software change on the car could change OBD behaviour.
- Small market: many certification costs are fixed, so low volume hurts.
- Liability if a device ever drains a 12 V battery or upsets the bus.

---

## 10. Next 5 steps

1. **Measure the car first.** With a meter, check pin 16 on a sleeping Ocean (locked 30+ min). Note your vLinker's draw too.
2. **Order the Stage 1 kit:** nRF9151-DK, an MCP2518FD/MCP251863 + transceiver breakout, an OBD plug, a 1NCE SIM.
3. **Do the listen-only capture** (test steps 3–4). Answer: classic or FD? Broadcast or UDS-only? Does the car still sleep on time?
4. **Get real quotes** from one PTCRB/INC lab (e.g. Element, Intertek) and one R10 Technical Service (e.g. Applus+, TÜV, VCA). Ask the lab about the FCC 15.103 exemption. Ask 1NCE for its US carriers and PSM/eDRX list.
5. **Decide US-first vs US + EU** using the real quotes and the break-even table. If going ahead, start Rev A schematic based on Section 4.
